from __future__ import annotations

from concurrent.futures import Future, ThreadPoolExecutor, as_completed
import hashlib
import re
import time
from typing import Any

from .config import Settings
from .problem_cache import POLICY
from . import array_plan, draft_spec, generator_plan, problem_context
from .invocation import workflow_deadline, current_invocation
from .checkpoint import STAGES, VERSION, digest
from .llm_client import OutputTruncated, ProviderServerError
from .llm_client import InvocationBudget, LlmClient, LlmError, LlmTimeoutError, ModelCallLimitError
from .problem_schemas import (
    DuplicateTestInput,
    InputSpecMismatch,
    ProblemGenerationRequest,
    ProblemRepairRequest,
    MAX_REVIEW_ISSUES, MAX_REVIEW_ISSUE, MAX_REVIEW_GUIDANCE, ALLOWED_REPAIR_TARGETS, ReviewError,
    MissingExecutableEvidence,
    MissingRepairInputSpec,
    ValidationError,
    validate_correctness_evidence,
    normalize_problem_key_in_candidate,
    PROBLEM_KEY_REGEX,
    validate_problem_draft,
    validate_review,
    validate_solution_plan,
    validate_solution_sources,
    validate_test_cases,
    validate_validator_source,
)


EVIDENCE_RULES = (
    "The package must retain independent evidence and at least one genuinely reproducible check "
    "with executable=true. A check may reference the supplied validator or differential runs of "
    "the supplied solutions. Identify the exact programs, input scope, comparison and limitations. "
    "Differential agreement is not a proof. Mark it independentFromSolutions=false when it depends "
    "on the solutions and keep a separate independent argument. Never claim an absent brute-force "
    "oracle or invent execution results. Replace unsupported claims with supported checks. "
    "Do not require a source field on evidence or mark every entry non-executable."
)


class ProblemFailure(LlmError):
    def __init__(self, stage: str, rule: str, message: str):
        super().__init__(message)
        self.stage = stage
        self.rule = rule


class StatementLanguageError(ValidationError):
    pass


def _chinese_statement(problem):
    sections = (("题目描述", "description"), ("输入格式", "inputDescription"),
                ("输出格式", "outputDescription"), ("数据范围", "constraints"))
    for key in ("title", "description", "inputDescription", "outputDescription"):
        if not isinstance(problem.get(key), str) or not re.search(r"[一-鿿]", problem[key]):
            raise StatementLanguageError("Chinese statement required")
    if not isinstance(problem.get("constraints"), str) or not problem["constraints"].strip():
        raise ValidationError("Missing constraints")
    content = "\n\n".join(f"## {label}\n\n{problem[key].strip()}" for label, key in sections)
    return {**problem, "statementFormat": "MARKDOWN", "statementContent": content}


class ProblemGenerationWorkflow:
    """Candidate-only multi-agent workflow for an XCPC-style problem.

    Every model stage produces an untrusted candidate artifact. This service never
    generates official answers, writes题库 data, runs code, or publishes a problem;
    the Java orchestrator and its deterministic gates remain the authority.
    """

    MAX_REPAIR_ROUNDS = 2
    INITIAL_STAGES = (
        "problem_draft",
        "statement_samples",
        "solution_plan",
        "correctness_evidence",
        "validator",
        "primary_solutions",
        "independent_solutions",
        "test_plan",
        "review",
    )
    # Structured responses are large and an otherwise valid model can still
    # make a local semantic mistake (for example, duplicate test inputs).
    # Allow a bounded corrective attempt for those mistakes, but never retry
    # indefinitely or bypass deterministic validation.
    VALIDATION_RETRY_STAGES = frozenset(INITIAL_STAGES + ("repair",))

    def __init__(self, client: LlmClient, settings: Settings, *, clock=time.monotonic) -> None:
        self.client = client
        self.settings = settings
        self.clock = clock

    def run(self, value: ProblemGenerationRequest) -> dict[str, Any]:
        started = self.clock()
        repair_budget = min(self.MAX_REPAIR_ROUNDS, self.settings.llm_workflow_max_rounds)
        logical_calls = len(self.INITIAL_STAGES) + repair_budget * 2
        validation_retry_slots = (
            len(self.VALIDATION_RETRY_STAGES)
            * self.settings.llm_workflow_max_validation_retries
        )
        max_stage_calls = logical_calls + validation_retry_slots
        # A logical stage can require one transport retry or one structured
        # output fallback. Keep that transport budget separate from the stage
        # count so a transient upstream error cannot consume a later stage's
        # validation-retry slot unexpectedly.
        invocation = current_invocation.get()
        max_model_calls = min(max_stage_calls * 2 * (1 + self.settings.llm_max_transport_retries),
                              invocation.model_limit if invocation else 64)
        budget = InvocationBudget(
            deadline=workflow_deadline(started, self.settings.llm_workflow_timeout_seconds),
            max_stage_calls=max_stage_calls,
            max_model_calls=max_model_calls,
            clock=self.clock,
        )
        try:
            if invocation and invocation.approved_draft is not None:
                approved = invocation.approved_draft
                if set(approved) != {"problem", "inputSpec", "solutionPlan"}:
                    raise ValidationError("invalid approved draft")
                frozen = validate_problem_draft({k: approved[k] for k in ("problem", "inputSpec")})
                self._validate_draft_alignment(frozen, value)
                plan = validate_solution_plan(approved["solutionPlan"])
                return self._tests(value, frozen, plan, budget)
            inputs_only = bool(invocation and invocation.draft_only)
            level = problem_context.difficulty_prompt(value) if inputs_only else ""
            def check_draft(raw):
                candidate = validate_problem_draft(normalize_problem_key_in_candidate(raw), inputs_only=inputs_only)
                if level == problem_context.BEGINNER_PROMPT:
                    problem_context.check_beginner_draft(candidate)
                return candidate
            draft = self._call("problem_draft", value, budget, self._draft_schema(inputs_only), check_draft)
            self._validate_draft_alignment(draft, value)

            editor_schema = self._draft_schema(inputs_only)
            if inputs_only:
                row = editor_schema["properties"]["inputSpec"]["properties"]["lines"]["items"]
                row["properties"]["repeatCountFrom"] = {"type": ["string", "null"]}
                row["required"].append("repeatCountFrom")
            refined_draft = self._call(
                "statement_samples",
                {"request": value, "draft": draft},
                budget,
                editor_schema,
                check_draft,
            )
            self._validate_draft_alignment(refined_draft, value)

            plan = self._call(
                "solution_plan",
                {"request": value, "draft": refined_draft},
                budget,
                self._plan_schema(),
                validate_solution_plan,
            )
            artifacts = self._generate_parallel_artifacts(value, refined_draft, plan, budget)
            validator = artifacts["validator"]
            primary = artifacts["primary_solutions"]
            independent = artifacts["independent_solutions"]
            try:
                solutions = validate_solution_sources(
                    {"solutions": primary["solutions"] + independent["solutions"]},
                    value.target_languages,
                )["solutions"]
            except ValidationError:
                if invocation and invocation.checkpoint:
                    invocation.checkpoint.invalidate("independent_solutions")
                raise
            if inputs_only:
                programs = problem_context.program_context(validator, solutions)
                evidence = self._call(
                    "correctness_evidence",
                    {"request": value, "draft": refined_draft, "plan": plan, "programs": programs},
                    budget, problem_context.invariant_schema(), validate_correctness_evidence,
                    dependencies=(validator, solutions),
                )
            else:
                evidence = artifacts["correctness_evidence"]
            tests = {"testCases": []} if inputs_only else artifacts["test_plan"]
            package = {
                "problem": refined_draft["problem"],
                "inputSpec": refined_draft["inputSpec"],
                "solutionPlan": plan,
                "correctnessEvidence": evidence["evidence"],
                "validator": validator,
                "solutions": solutions,
                "testCases": tests["testCases"],
            }
            if invocation and invocation.sandbox_review:
                result = self._pending(package, budget)
                if invocation.draft_only:
                    result["_meta"]["draftOnly"] = True
                return result
            review = self._review(package, value, budget)
            repair_rounds = 0
            while not review["approved"] and repair_rounds < repair_budget:
                repair_rounds += 1
                repair_targets = tuple(review["repairTargets"])
                package = self._call(
                    "repair",
                    {
                        "request": value,
                        "package": package,
                        "review": review,
                        "repairTargets": list(repair_targets),
                    },
                    budget,
                    self._repair_schema(repair_targets, value.target_languages),
                    lambda raw: self._validate_repair_patch(
                        raw, package, value, repair_targets
                    ),
                )
                review = self._review(package, value, budget)
            if not review["approved"]:
                raise ProblemFailure("review", "REVIEW_REJECTED", "problem package did not pass the independent review")
            return {
                **package,
                "review": review,
                "_meta": {
                    "workflow": "xcpc-problem-v2",
                    "protocolVersion": "candidate-package-v2",
                    "status": "CANDIDATE_READY",
                    "candidateOnly": True,
                    "containsOfficialAnswers": False,
                    "repairRounds": repair_rounds,
                    "repairBudget": repair_budget,
                    # Keep maxCalls as the backwards-compatible model-call
                    # cap; expose the distinct stage cap for diagnostics.
                    "maxCalls": max_model_calls,
                    "maxStageCalls": max_stage_calls,
                    "maxModelCalls": max_model_calls,
                    "stageCalls": budget.stage_calls,
                    "modelCalls": budget.model_calls,
                    "stageCallCounts": dict(budget.stage_call_counts),
                    "attempts": list(budget.attempts),
                    "durationMs": max(0, int((self.clock() - started) * 1000)),
                },
            }
        except (LlmTimeoutError, ModelCallLimitError):
            raise
        except ValidationError as exc:
            raise ProblemFailure("package", "INVALID_OUTPUT", str(exc)) from exc

    def repair(self, value: ProblemRepairRequest) -> dict[str, Any]:
        """Apply a bounded model patch after Java reports a deterministic failure.

        The feedback is server-classified and never contains hidden expected outputs.
        The model still returns candidate-only content; Java must rerun every
        deterministic gate before the repaired package can enter teacher review.
        """
        started = self.clock()
        request = value.request
        package = self._validate_package(value.package, request)
        repair_budget = max(1, min(self.MAX_REPAIR_ROUNDS, self.settings.llm_workflow_max_rounds))
        logical_calls = repair_budget * 2
        validation_retry_slots = (
            logical_calls * self.settings.llm_workflow_max_validation_retries
        )
        max_stage_calls = logical_calls + validation_retry_slots
        invocation = current_invocation.get()
        max_model_calls = min(max_stage_calls * 2 * (1 + self.settings.llm_max_transport_retries),
                              invocation.model_limit if invocation else 64)
        budget = InvocationBudget(
            deadline=workflow_deadline(started, self.settings.llm_workflow_timeout_seconds),
            max_stage_calls=max_stage_calls,
            max_model_calls=max_model_calls,
            clock=self.clock,
        )
        review = {
            "approved": False,
            "issues": list(value.issues),
            "repairGuidance": value.repair_guidance,
            "repairTargets": list(value.repair_targets),
        }
        repair_rounds = 0
        try:
            if value.solution_target:
                if not invocation or not invocation.sandbox_review:
                    raise ValidationError("targeted repair requires sandbox review")
                return self._repair_reference(value, package, budget)
            while repair_rounds < repair_budget:
                repair_rounds += 1
                repair_targets = tuple(review["repairTargets"])
                package = self._call(
                    "repair",
                    {
                        "request": request,
                        "package": package,
                        "review": review,
                        "repairTargets": list(repair_targets),
                        "deterministicFeedback": True,
                    },
                    budget,
                    self._repair_schema(repair_targets, request.target_languages),
                    lambda raw: self._validate_repair_patch(
                        raw, package, request, repair_targets
                    ),
                )
                if invocation and invocation.sandbox_review:
                    return self._pending(package, budget)
                review = self._review(package, request, budget)
                if review["approved"]:
                    return {
                        **package,
                        "review": review,
                        "_meta": {
                            "workflow": "xcpc-problem-repair-v1",
                            "protocolVersion": "candidate-package-v2",
                            "status": "CANDIDATE_REPAIRED",
                            "candidateOnly": True,
                            "containsOfficialAnswers": False,
                            "repairRounds": repair_rounds,
                            "repairBudget": repair_budget,
                            "maxCalls": max_model_calls,
                            "maxStageCalls": max_stage_calls,
                            "maxModelCalls": max_model_calls,
                            "stageCalls": budget.stage_calls,
                            "modelCalls": budget.model_calls,
                            "stageCallCounts": dict(budget.stage_call_counts),
                            "attempts": list(budget.attempts),
                            "durationMs": max(0, int((self.clock() - started) * 1000)),
                        },
                    }
            raise ProblemFailure("review", "REVIEW_REJECTED", "repaired problem package did not pass the independent review")
        except (LlmTimeoutError, ModelCallLimitError):
            raise
        except ValidationError as exc:
            raise ProblemFailure("package", "INVALID_OUTPUT", str(exc)) from exc

    def _repair_reference(self, value, package, budget):
        target = value.solution_target
        language, role = target["language"], target["role"]
        solutions = package["solutions"]
        index = next(i for i, s in enumerate(solutions) if s["language"] == language and s["role"] == role)
        original = solutions[index]

        def replace(raw):
            updated = validate_solution_sources(raw, (language,), role)["solutions"][0]
            if updated["sourceCode"].strip() == original["sourceCode"].strip():
                raise ValidationError("failed program unchanged")
            merged = [*solutions[:index], updated, *solutions[index + 1:]]
            return self._validate_package({**package, "solutions": merged}, value.request)

        # The failing implementation is sufficient. Keep sibling sources, test data and generator private.
        context = {k: package[k] for k in ("problem", "inputSpec", "solutionPlan")}
        context["solutions"] = [original]
        result = self._call("repair", {"request": value.request, "package": context,
                            "repairTargets": ["SOLUTIONS"], "solutionTarget": target},
                            budget, self._sources_schema((language,), role), replace)
        return self._pending(result, budget)

    def _tests(self, value, draft, plan, budget):
        return self._call(
            "test_plan", {"request": value, "draft": draft, "plan": plan}, budget,
            self._tests_schema(),
            lambda raw: validate_test_cases(
                raw, value.test_case_count,
                tuple(sample["inputData"] for sample in draft["problem"]["samples"]),
                input_spec=draft["inputSpec"],
            ),
        )

    def _generate_parallel_artifacts(
        self,
        value: ProblemGenerationRequest,
        refined_draft: dict[str, Any],
        plan: dict[str, Any],
        budget: InvocationBudget,
    ) -> dict[str, dict[str, Any]]:
        """Run independent content roles concurrently after the plan is stable.

        All roles receive the same reviewed draft and algorithm plan.  The
        independent solution never receives PRIMARY source, and the test-design
        role receives neither solution source. Teacher drafts defer evidence
        until the validator and both solution roles have returned.
        """
        common = {"request": value, "draft": refined_draft, "plan": plan}
        jobs = {}
        invocation = budget.invocation
        if not invocation or not invocation.draft_only:
            jobs["correctness_evidence"] = lambda: self._call(
                "correctness_evidence", common, budget,
                self._evidence_schema(), validate_correctness_evidence,
            )
        jobs.update({
            "validator": lambda: self._call(
                "validator", common, budget,
                self._validator_schema(), validate_validator_source,
            ),
            "primary_solutions": lambda: self._call(
                "primary_solutions", {**common, "role": "PRIMARY"}, budget,
                self._sources_schema(value.target_languages, "PRIMARY"),
                lambda raw: validate_solution_sources(raw, value.target_languages, "PRIMARY"),
            ),
            "independent_solutions": lambda: self._call(
                "independent_solutions", {**common, "role": "INDEPENDENT"}, budget,
                self._sources_schema(value.target_languages, "INDEPENDENT"),
                lambda raw: validate_solution_sources(raw, value.target_languages, "INDEPENDENT"),
            ),
        })
        if not invocation or not invocation.draft_only:
            jobs["test_plan"] = lambda: self._tests(value, refined_draft, plan, budget)
        # Keep the fan-out inside the Agent's configured in-flight request
        # envelope.  Otherwise one workflow can create five upstream calls
        # while the HTTP server only promises a much smaller concurrency cap.
        max_workers = max(
            1,
            min(
                len(jobs),
                self.settings.llm_workflow_max_parallel_stages,
                self.settings.max_concurrent_requests,
            ),
        )
        if max_workers == 1:
            return {name: job() for name, job in jobs.items()}

        executor = ThreadPoolExecutor(max_workers=max_workers, thread_name_prefix="xcpc-agent")
        futures: dict[Future[dict[str, Any]], str] = {
            executor.submit(job): name for name, job in jobs.items()
        }
        results: dict[str, dict[str, Any]] = {}
        try:
            for future in as_completed(futures):
                name = futures[future]
                results[name] = future.result()
            return results
        except BaseException:
            for future in futures:
                future.cancel()
            raise
        finally:
            executor.shutdown(wait=True, cancel_futures=True)

    @staticmethod
    def _validate_draft_alignment(draft: dict[str, Any], request: ProblemGenerationRequest) -> None:
        problem = draft["problem"]
        if problem["difficulty"] != request.difficulty:
            raise ValidationError("problem difficulty does not match request")
        if set(problem["supportedLanguages"]) != set(request.target_languages):
            raise ValidationError("problem supportedLanguages must match targetLanguages")

    @staticmethod
    def _pending(package, budget):
        return {**package, "review": {"pendingSandbox": True},
                "_meta": {"protocolVersion": "sandbox-review-v1", "candidateOnly": True,
                          "modelCalls": budget.model_calls}}

    def review_checked(self, payload):
        if not isinstance(payload, dict) or set(payload) != {"request", "package", "checks"}:
            raise ValidationError("invalid sandbox review envelope")
        request = ProblemGenerationRequest.from_json({"request": payload["request"]})
        package = self._validate_package(payload["package"], request)
        expected = dict(samples=len(package["problem"]["samples"]), cases=request.test_case_count,
                        solutions=len(package["solutions"]), validatorPassed=True, differentialPassed=True)
        checks = payload["checks"]
        if isinstance(package["testCases"], dict) and isinstance(checks, dict) and "rescaled" in checks:
            if type(checks["rescaled"]) is not bool:
                raise ValidationError("rescaled must be a boolean")
            expected["rescaled"] = checks["rescaled"]
        if (checks != expected or any(type(checks[k]) is not type(v) for k, v in expected.items())):
            raise ValidationError("sandbox results do not match the candidate")
        started = self.clock()
        inv = current_invocation.get()
        budget = InvocationBudget(workflow_deadline(started, self.settings.llm_workflow_timeout_seconds),
                                  2, min(4, inv.model_limit if inv else 4), clock=self.clock)
        review = self._review(package, request, budget, expected)
        return {"review": review, "_meta": {"protocolVersion": "sandbox-review-v1", "modelCalls": budget.model_calls}}

    def _review(self, package, request, budget, checks=None):
        data = {"request": request, "package": package}
        if checks is not None:
            data["checks"] = checks
        return self._call(
            "review", data,
            budget,
            self._review_schema(),
            validate_review,
        )

    @staticmethod
    def _validate_draft_candidate(raw: Any) -> dict[str, Any]:
        """Normalize the model's identifier typo before strict validation.

        The problem key is an internal slug.  Keep all other draft fields under
        the strict validator so a model cannot bypass content or shape checks.
        """
        return validate_problem_draft(normalize_problem_key_in_candidate(raw))

    def _call(self, stage: str, data: Any, budget: InvocationBudget, schema: dict[str, Any], validator,
              *, dependencies=None):
        if stage == "test_plan":
            spec = data["draft"]["inputSpec"]
            if budget.invocation and budget.invocation.generator and generator_plan.required(spec):
                count = data["request"].test_case_count
                schema["properties"]["testCases"] = generator_plan.schema(count)
                def validator(raw):
                    return generator_plan.validate(raw, count, spec)
            elif limit := array_plan.array_limit(spec):
                array_plan.use_segments(schema["properties"]["testCases"], limit, data["request"].test_case_count)
        invocation = budget.invocation
        checkpoint = invocation.checkpoint if invocation and stage in STAGES else None
        if checkpoint is None:
            return self._generate_stage(stage, data, budget, schema, validator)

        def checked(raw):
            result = validator(raw)
            if stage in {"problem_draft", "statement_samples"}:
                self._validate_draft_alignment(result, data if stage == "problem_draft" else data["request"])
            # Publish the validated artifact before the corresponding completion event.
            checkpoint.save(stage, key, result)
            return result

        budget.ensure_time()
        identity = [VERSION, stage, self._json_safe(data), schema, self._system_prompt(stage)]
        if dependencies is not None:
            # Implementation changes invalidate evidence even if the description stayed identical.
            identity.extend([digest(dependencies), problem_context.INVARIANT_PROMPT])
        if invocation.sandbox_review and stage in {"problem_draft", "statement_samples"}:
            identity.append("zh-markdown-v1")
        if invocation.draft_only:
            level = problem_context.difficulty_prompt(data if stage == "problem_draft" else data["request"])
            if level:
                identity.append(level)
        key = digest(identity)
        value = checkpoint.restore(stage, key, checked)
        if value is None:
            value = self._generate_stage(stage, data, budget, schema, checked)
        else:
            invocation.reused(stage)
            budget.log_event("agent.stage.reused", stage)
        return value

    def _generate_stage(self, stage, data, budget, schema, validator):
        limit = None
        model_data = self._json_safe(data)
        invariant_only = stage == "correctness_evidence" and "programs" in model_data
        if budget.invocation and budget.invocation.draft_only and "draft" in model_data:
            # These fields are deterministic copies of the four sections and first sample.
            for key in ("sampleInput", "statementContent", "statementFormat"):
                model_data["draft"]["problem"].pop(key, None)
        frozen_samples = {}
        compose_statement = (stage in {"problem_draft", "statement_samples", "repair"}
                             and "inputSpec" in schema["properties"] and budget.invocation
                             and budget.invocation.sandbox_review)
        if compose_statement:
            problem_schema = schema["properties"]["problem"]
            for key in ("statementFormat", "statementContent"):
                del problem_schema["properties"][key]
                problem_schema["required"].remove(key)
            request = data if stage == "problem_draft" else data["request"]
            if budget.invocation.draft_only and problem_context.difficulty_prompt(request) == problem_context.BEGINNER_PROMPT:
                lines = schema["properties"]["inputSpec"]["properties"]["lines"]
                lines.update(minItems=1, maxItems=3)
                row = lines["items"]["properties"]
                row["repeat"]["enum"] = ["1"]
                row["tokens"].update(minItems=1, maxItems=3)
                row["tokens"]["items"]["properties"]["type"]["enum"] = ["INT"]
        if stage == "statement_samples":
            model_data["draft"]["inputSpec"] = draft_spec.for_model(data["draft"]["inputSpec"])
        elif stage == "repair" and "inputSpec" in schema["properties"]:
            model_data["package"]["inputSpec"] = draft_spec.for_model(data["package"]["inputSpec"])
            if budget.invocation and budget.invocation.sandbox_review:
                problem_schema = schema["properties"]["problem"]
                for key in ("sampleInput", "sampleOutput", "samples"):
                    frozen_samples[key] = data["package"]["problem"][key]
                    del problem_schema["properties"][key]
                    problem_schema["required"].remove(key)
        guidance = ""
        if stage == "test_plan":
            if schema["properties"]["testCases"]["type"] == "object":
                guidance = generator_plan.instructions(data["draft"]["inputSpec"], data["request"].test_case_count)
            else:
                limit = array_plan.array_limit(data["draft"]["inputSpec"])
        elif stage == "repair" and "solutionTarget" in data:
            target = data["solutionTarget"]
            guidance = (
                f"Single-program repair: return only one {target['language']} {target['role']} solution. "
                f"Sandbox verdict {target['reason']} on {target['scope']}. Change the failing implementation, "
                "not just formatting. All other programs and tests are frozen. Do not return a full matrix."
            )
            if target["reason"] == "TIME":
                guidance += (" Re-evaluate worst-case time. Use buffered I/O and primitive arrays, avoid boxed "
                             "collections, repeated allocation and per-query linear scans. Handle EOF safely.")
        elif stage in {"review", "repair"}:
            package = model_data["package"]
            if isinstance(package["testCases"], dict):
                count = data["request"].test_case_count
                guidance = generator_plan.review_instructions(
                    package["testCases"], package["inputSpec"], model_data.get("checks", {}))
                if stage == "repair" and "testCases" in schema["properties"]:
                    guidance = generator_plan.instructions(package["inputSpec"], count)
                    schema["properties"]["testCases"] = generator_plan.schema(count)
            elif array_plan.array_limit(package["inputSpec"]):
                package["testCases"] = [array_plan.compact_case(case) for case in package["testCases"]]
                guidance = array_plan.SEGMENT_DESCRIPTION
                if stage == "repair" and "testCases" in schema["properties"] and "inputSpec" not in schema["properties"]:
                    limit = array_plan.array_limit(package["inputSpec"])
                    array_plan.use_segments(schema["properties"]["testCases"], limit, data["request"].test_case_count)
        if limit:
            requested = data["request"].test_case_count
            guidance = array_plan.instructions(limit, requested)

        retained = None
        proposed = None

        def validate_response(raw):
            nonlocal proposed
            if invariant_only:
                return validator(problem_context.assemble_evidence(raw, data["programs"]))
            if compose_statement and isinstance(raw, dict) and isinstance(raw.get("problem"), dict):
                raw = {**raw, "problem": _chinese_statement(raw["problem"])}
            if frozen_samples and isinstance(raw, dict) and isinstance(raw.get("problem"), dict):
                raw = {**raw, "problem": {**raw["problem"], **frozen_samples}}
            if stage in {"problem_draft", "statement_samples", "repair"} and "inputSpec" in schema["properties"]:
                raw = draft_spec.from_model(raw)
            if retained is not None:
                if not isinstance(raw, dict) or set(raw) != {"correctnessEvidence"}:
                    raise ValidationError("only correctnessEvidence may be replaced")
                return validator({**retained, **raw})
            if limit:
                if not isinstance(raw, dict):
                    raise ValidationError("expected an array test plan")
                raw = {**raw, "testCases": array_plan.expand_cases(raw.get("testCases"), limit, requested)}
            if stage == "repair":
                proposed = raw
            return validator(raw)

        max_retries = (
            self.settings.llm_workflow_max_validation_retries
            if stage in self.VALIDATION_RETRY_STAGES
            else 0
        )
        if stage == "review":
            max_retries = min(1, max_retries)
        if stage in STAGES and budget.invocation and budget.invocation.checkpoint and budget.invocation.checkpoint.resuming:
            max_retries = 0
        validation_feedback = ""
        sample_feedback = ""
        for validation_attempt in range(max_retries + 1):
            def payload_builder(structured: bool) -> dict[str, Any]:
                system_prompt = self._system_prompt("generator" if stage == "test_plan" and guidance and not limit else stage)
                if invariant_only:
                    system_prompt = POLICY + problem_context.INVARIANT_PROMPT
                if budget.invocation and budget.invocation.draft_only:
                    request = data if stage == "problem_draft" else data["request"]
                    system_prompt += problem_context.difficulty_prompt(request)
                if stage == "review" or (stage == "repair" and "correctnessEvidence" in schema["properties"]):
                    system_prompt += "\n" + EVIDENCE_RULES
                if stage == "repair" and "solutionTarget" in data:
                    system_prompt = POLICY + "Repair exactly one failed program. Return only the solutions array in a JSON object."
                elif stage == "repair":
                    system_prompt += "\nRequired replacement fields: " + ", ".join(schema["required"]) + "."
                    system_prompt += (
                        " Reviewer suggestions cannot override the platform calling convention. "
                        "Fix concrete inconsistencies. Evidence describes a reproducible procedure before "
                        "the next run. Use timeless language, never assert a run has or has not occurred."
                    )
                    if "inputSpec" in schema["required"]:
                        system_prompt += " DRAFT always requires both problem and inputSpec, even if inputSpec is unchanged. "
                        system_prompt += draft_spec.INSTRUCTIONS
                        if frozen_samples:
                            system_prompt += "The sandbox-verified samples are fixed. Omit all sample fields from your patch."
                if stage == "review" and "checks" in data:
                    facts = data["checks"]
                    system_prompt += (
                        f" Executed scope: {facts['cases']} generated cases, {facts['samples']} public samples, "
                        f"{facts['solutions']} solution programs. Validator and differential checks passed. "
                        "Treat correctnessEvidence as a procedure and checks as its separate run report. "
                        "Do not require the plan to restate run counts, descriptor IDs, timestamps or verdicts. "
                        "Still reject false coverage claims and references to nonexistent programs. "
                        "For numeric safety, derive bounds from the operation limits and implementation; "
                        "name a reachable overflowing expression or a specific proof gap. "
                        " The platform has executed the validator and compared the supplied solutions on the "
                        "materialized cases. Checks describe only those runs. Focus on statement ambiguity, "
                        "not the execution timestamp. Evidence was authored BEFORE the sandbox ran. "
                        "The checks object was supplied AFTER execution by the platform, not claimed by a model. "
                        "A planned check or previously unavailable result is compatible with a later pass. "
                        "Reject false claims about absent checks or unsupported proofs. Focus on "
                        "proof gaps and concrete counterexamples. Do not speculate about failed runs, demand "
                        "logs, or treat passing cases as a proof. Report only unresolved blocking defects."
                    )
                if compose_statement:
                    system_prompt += (
                        " 用简体中文写标题、题目描述、输入格式、输出格式和数据范围。标题为纯文本。"
                        "各段用 Markdown，数学公式用 $...$ 或 $$...$$，保留变量名和要求输出的字面量。"
                        "不要重复标题、章节名、样例或完整题面，平台会自动排版。problemKey 保持 ASCII。"
                    )
                if guidance:
                    system_prompt += "\n\n" + guidance
                if stage == "test_plan" and budget.invocation and budget.invocation.test_retry:
                    system_prompt += (
                        " The previous generator failed validation. Keep the approved problem, InputSpec "
                        "and sample set unchanged. Construct a fresh plan. For every fixed small case, "
                        "compare its printed input with all samples and avoid exact duplicates."
                    )
                    if budget.invocation.test_retry == "GENERATOR_INVALID":
                        system_prompt += (
                            " The previous input violated the machine-readable layout or size. "
                            "Trace each branch including minimum sizes. A block with repeat='n' MUST emit "
                            "at least one row even if the statement also permits zero. In that situation "
                            "choose the smallest mutually legal nonempty instance, adjust dependent "
                            "header counts and vertex bounds, and preserve trailing lines. Use zero rows "
                            "only with repeat='*'. Never claim coverage of an omitted boundary."
                        )
                if sample_feedback:
                    system_prompt += "\n\n" + sample_feedback
                if validation_feedback:
                    # Keep corrective guidance in the trusted system prompt;
                    # never merge model-controlled error text into task data.
                    system_prompt += "\n\n" + validation_feedback
                return self.client._role_payload(  # noqa: SLF001 - shared transport policy is intentional
                    system_prompt,
                    model_data,
                    f"xcpc_{stage}",
                    schema,
                    structured,
                    # A caller-provided seed keeps a generation reproducible,
                    # but reusing the exact same seed for every role makes
                    # deterministic providers likely to emit byte-for-byte
                    # identical PRIMARY and INDEPENDENT programs. Derive a
                    # stable, role/attempt-specific seed instead. This keeps
                    # retries reproducible while preserving the independence
                    # contract between solution agents.
                    self._seed_from_data(data, stage, validation_attempt),
                )

            try:
                return self.client._invoke_stage(  # noqa: SLF001 - shared transport policy is intentional
                    stage,
                    payload_builder,
                    validate_response,
                    budget,
                    transport_retries=self.settings.llm_max_transport_retries,
                    request_timeout_seconds=self.settings.llm_problem_stage_timeout_seconds,
                )
            except OutputTruncated as exc:
                raise ProblemFailure(stage, "INVALID_OUTPUT", str(exc)) from exc
            except (LlmError, ValidationError) as exc:
                if validation_attempt >= max_retries or not self._is_schema_validation_failure(exc):
                    if isinstance(exc, ProviderServerError):
                        rule = "PROVIDER_5XX"
                    elif stage == "review" and self._is_schema_validation_failure(exc):
                        cause = exc.__cause__ if isinstance(exc, LlmError) else exc
                        rule = cause.rule if isinstance(cause, ReviewError) else "REVIEW_INVALID"
                    elif isinstance(exc, DuplicateTestInput) or isinstance(exc.__cause__, DuplicateTestInput):
                        rule = "DUPLICATE_INPUT"
                    elif self._is_schema_validation_failure(exc):
                        rule = "INVALID_OUTPUT"
                    else:
                        raise
                    raise ProblemFailure(stage, rule, str(exc)) from exc
                reason = exc.__cause__ if isinstance(exc, LlmError) else exc
                if isinstance(reason, problem_context.BeginnerMismatch):
                    validation_feedback = "上一版超出了语法入门难度。改为类似 A+B 的单组小整数直接计算，删除数组、循环及查询。"
                    continue
                if invariant_only:
                    validation_feedback = "只返回一个 JSON 对象。invariant 和 scope 是非空字符串，limitations 是字符串数组。"
                    continue
                if isinstance(reason, StatementLanguageError):
                    validation_feedback = "上次题面缺少中文。title、description、inputDescription、outputDescription 各字段都要有简体中文说明。"
                    continue
                if stage in {"problem_draft", "statement_samples"} and isinstance(reason, InputSpecMismatch):
                    sample_feedback = reason.sample_feedback()
                if stage == "repair" and "solutionTarget" in data:
                    validation_feedback = "Submit exactly one replacement with changed source, matching the given language and role."
                    continue
                if isinstance(reason, draft_spec.LayoutError):
                    validation_feedback = (
                        "Invalid array position. Use null on query and ordinary lines. For an array use "
                        "one token and reference an earlier scalar integer by its 1-based line:column."
                    )
                    continue
                if stage == "review":
                    validation_feedback = {
                        "REVIEW_ISSUE_TOO_LONG": f"An issue exceeded {MAX_REVIEW_ISSUE} characters. Summarize each defect in one short sentence.",
                        "REVIEW_TARGETS_MISSING": "Rejected verdict lacks repairTargets. Select the affected fields or approve if there is no defect.",
                        "REVIEW_CONFLICT": "The verdict and requested edits conflict. Return one consistent verdict.",
                    }.get(getattr(reason, "rule", ""), self._validation_retry_feedback(stage))
                    continue
                if stage == "repair" and isinstance(reason, MissingRepairInputSpec):
                    validation_feedback = "The previous DRAFT omitted inputSpec. Include the full inputSpec alongside problem."
                    continue
                if stage == "repair" and isinstance(reason, MissingExecutableEvidence):
                    validation_feedback = "The last evidence had no executable check. Supply one supported by this package."
                    if retained is None and isinstance(proposed, dict) and "correctnessEvidence" in proposed:
                        # Check all sibling fields before narrowing the retry. The old evidence
                        # is used only for this preflight and can never satisfy the final patch.
                        siblings = {k: v for k, v in proposed.items() if k != "correctnessEvidence"}
                        try:
                            checked = validator({**siblings, "correctnessEvidence": data["package"]["correctnessEvidence"]})
                        except ValidationError:
                            continue
                        retained = siblings
                        target = ["CORRECTNESS_EVIDENCE"]
                        schema = self._repair_schema(tuple(target), data["request"].target_languages)
                        model_data = {**model_data, "repairTargets": target,
                                      "review": {**model_data["review"], "repairTargets": target},
                                      "package": {**checked, "correctnessEvidence": proposed["correctnessEvidence"]}}
                        if isinstance(checked["testCases"], list) and array_plan.array_limit(checked["inputSpec"]):
                            model_data["package"]["testCases"] = [array_plan.compact_case(c) for c in checked["testCases"]]
                        guidance = "Only replace correctnessEvidence. Other requested edits have already been supplied."
                        limit = None
                    continue
                validation_feedback = ("Correct the generator contract, source and case sizes. Return no literal inputs."
                                       if stage == "test_plan" and guidance and not limit
                                       else self._validation_retry_feedback(stage))

        # The loop always returns or raises; retain a defensive guard for
        # future edits to the retry policy.
        raise LlmError(f"LLM stage {stage} validation retry loop exhausted")

    @staticmethod
    def _is_schema_validation_failure(exc: BaseException) -> bool:
        """Recognize local response validation without echoing model output."""
        if isinstance(exc, (LlmTimeoutError, ModelCallLimitError)):
            return False
        if isinstance(exc, ValidationError):
            return True
        return "returned invalid output" in str(exc).lower()

    @staticmethod
    def _validation_retry_feedback(stage: str) -> str:
        """Return bounded, static corrective guidance for a retry.

        The raw exception and response are intentionally omitted: model output
        is untrusted and must not become trusted instructions for a later call.
        """
        common = (
            "The previous JSON artifact failed deterministic local validation. "
            "Generate a complete replacement artifact that exactly matches the "
            "requested schema; do not explain the correction and do not omit fields."
        )
        if stage == "test_plan":
            return common + (
                " Before returning, canonicalize every input by converting CRLF/CR "
                "to LF, removing trailing whitespace, and adding one final newline. "
                "Compare all inputs pairwise and against every sample input. Return "
                "exactly the requested number of distinct legal cases covering at "
                "least three categories."
            )
        if stage in {"problem_draft", "statement_samples"}:
            return common + (
                " Re-check that there are two to five non-empty legal samples, the "
                "sample inputs follow the requested schema, and every constraint "
                "agrees with InputSpec. In this protocol repeat=1 means exactly one "
                "line, repeat=n means one or more lines, and repeat=* means zero or "
                "more lines; repeat=n is not an automatic binding to a variable named "
                "n. Manually count tokens on every sample line against the declared "
                "token rules before returning, especially for variable-length arrays."
            )
        if stage == "independent_solutions":
            return common + (
                " Re-check the complete requested language/role matrix and return a "
                "complete compilable INDEPENDENT source for every language. Do not "
                "return a byte-for-byte copy of another role's source. Re-derive the "
                "algorithm independently and, where the problem permits, use a "
                "different implementation strategy or control/data flow; comments or "
                "whitespace alone are not sufficient. Never include expected outputs "
                "or answer fields."
            )
        if stage in {"primary_solutions", "repair"}:
            return common + (
                " Re-check the complete requested language/role matrix, keep every "
                "source compilable and distinct where required, and never include "
                "expected outputs or answer fields."
            )
        if stage == "validator":
            return common + (
                " Return one complete standalone C++17 validator that rejects every "
                "malformed or out-of-range input and never computes or prints a "
                "solution answer."
            )
        if stage == "correctness_evidence":
            return common + EVIDENCE_RULES
        if stage == "review":
            return common + (
                " Return only the review object with boolean approved, issues, "
                "repairGuidance, and repairTargets."
            )
        if stage == "repair":
            return common + (
                " Return exactly the top-level replacement fields named by repairTargets. "
                "Do not return unchanged package fields, wrapper objects, review metadata, "
                "or official answers. Preserve every unaffected semantic contract."
            )
        return common

    @staticmethod
    def _repair_fields(targets: tuple[str, ...]) -> tuple[str, ...]:
        mapping = {
            "DRAFT": ("problem", "inputSpec"),
            "SOLUTION_PLAN": ("solutionPlan",),
            "CORRECTNESS_EVIDENCE": ("correctnessEvidence",),
            "VALIDATOR": ("validator",),
            "SOLUTIONS": ("solutions",),
            "TEST_CASES": ("testCases",),
        }
        fields: list[str] = []
        for target in targets:
            try:
                target_fields = mapping[target]
            except KeyError as exc:
                raise ValidationError("review requested an unknown repair target") from exc
            for field in target_fields:
                if field not in fields:
                    fields.append(field)
        if not fields:
            raise ValidationError("repair requires at least one target field")
        return tuple(fields)

    def _validate_repair_patch(
        self,
        raw: Any,
        current: dict[str, Any],
        request: ProblemGenerationRequest,
        targets: tuple[str, ...],
    ) -> dict[str, Any]:
        if not isinstance(raw, dict):
            raise ValidationError("repair patch must be an object")
        expected = set(self._repair_fields(targets))
        unknown = set(raw) - expected
        missing = expected - set(raw)
        if unknown:
            raise ValidationError(f"repair patch contains unknown fields: {sorted(unknown)}")
        if missing == {"inputSpec"}:
            raise MissingRepairInputSpec("repair patch is incomplete: missing inputSpec")
        if missing:
            raise ValidationError(f"repair patch is incomplete: missing {sorted(missing)}")
        merged = dict(current)
        merged.update(raw)
        return self._validate_package(merged, request)

    def _validate_package(self, raw: Any, request: ProblemGenerationRequest) -> dict[str, Any]:
        root = self._strict_package_shape(raw)
        draft = self._validate_draft_candidate({"problem": root["problem"], "inputSpec": root["inputSpec"]})
        self._validate_draft_alignment(draft, request)
        plan = validate_solution_plan(root["solutionPlan"])
        evidence = validate_correctness_evidence({"evidence": root["correctnessEvidence"]})
        validator = validate_validator_source(root["validator"])
        solutions = validate_solution_sources({"solutions": root["solutions"]}, request.target_languages)
        tests = generator_plan.validate({"testCases": root["testCases"]}, request.test_case_count,
                                        draft["inputSpec"]) if isinstance(root["testCases"], dict) else validate_test_cases(
            {"testCases": root["testCases"]},
            request.test_case_count,
            tuple(sample["inputData"] for sample in draft["problem"]["samples"]),
            input_spec=draft["inputSpec"],
        )
        return {
            "problem": draft["problem"],
            "inputSpec": draft["inputSpec"],
            "solutionPlan": plan,
            "correctnessEvidence": evidence["evidence"],
            "validator": validator,
            "solutions": solutions["solutions"],
            "testCases": tests["testCases"],
        }

    @staticmethod
    def _strict_package_shape(value: Any) -> dict[str, Any]:
        if not isinstance(value, dict):
            raise ValidationError("problem package must be an object")
        expected = {
            "problem", "inputSpec", "solutionPlan", "correctnessEvidence",
            "validator", "solutions", "testCases",
        }
        unknown = set(value) - expected
        if unknown:
            raise ValidationError(f"problem package contains unknown fields: {sorted(unknown)}")
        if not all(key in value for key in expected):
            raise ValidationError("problem package is incomplete")
        return value

    @staticmethod
    def _seed_from_data(value: Any, stage: str = "", attempt: int = 0) -> int | None:
        request = value if isinstance(value, ProblemGenerationRequest) else value.get("request") if isinstance(value, dict) else None
        if not isinstance(request, ProblemGenerationRequest) or request.seed is None:
            return None
        if not stage:
            return request.seed
        # OpenAI-compatible APIs generally accept a signed 32-bit seed. Use a
        # deterministic digest rather than Python's process-randomized hash so
        # the same request produces the same role/attempt seed across restarts.
        material = f"codingstar-xcpc:{request.seed}:{stage}:{attempt}".encode("utf-8")
        derived = int.from_bytes(hashlib.sha256(material).digest()[:8], "big")
        return derived % 2_147_483_647

    @staticmethod
    def _json_safe(value: Any) -> Any:
        if isinstance(value, ProblemGenerationRequest):
            return {
                "topicHint": value.topic_hint,
                "difficulty": value.difficulty,
                "targetLanguages": list(value.target_languages),
                "testCaseCount": value.test_case_count,
                "additionalRequirements": value.additional_requirements,
                "seed": value.seed,
            }
        if isinstance(value, dict):
            return {key: ProblemGenerationWorkflow._json_safe(item) for key, item in value.items()}
        if isinstance(value, list):
            return [ProblemGenerationWorkflow._json_safe(item) for item in value]
        return value

    @staticmethod
    def _system_prompt(stage: str) -> str:
        common = POLICY
        if stage in {"solution_plan", "repair"}:
            common += " 请用简体中文撰写题解、证明与复杂度说明，公式用 Markdown 数学语法。"
        if stage in {"problem_draft", "statement_samples"}:
            common += draft_spec.INSTRUCTIONS
            invocation = current_invocation.get()
            if invocation and invocation.draft_only:
                if stage == "statement_samples":
                    common += draft_spec.ROW_COUNTS
                common += (
                    "For public examples only generate inputs: samples is an array of objects with inputData only. "
                    "Do not compute, predict or embed example outputs or worked examples anywhere. "
                    "The sandbox computes answers. Describe the output format, not sample results. "
                )
            else:
                common += "Mirror the first inputData and outputData in sampleInput and sampleOutput. "
        if stage in {"primary_solutions", "independent_solutions"}:
            common += (
                "Check worst-case cost against the actual time and memory limits. For Java 21 large inputs "
                "prefer primitive arrays, buffered byte input with EOF handling, and buffered output. "
                "Avoid hot-loop boxing, per-element objects and repeated string concatenation. "
                "For C17 use standard C with safe buffer sizes and sufficient integer widths. "
                "For Python 3 use only the standard library and buffered I/O for large inputs. "
            )
        prompts = {
            "generator": common + "Return a single testCases object with language CPP17, sourceCode, and cases. "
                         "Each case has category, size and rationale only. Follow the supplied JSON schema.",
            "problem_draft": common + "Act as the problem design agent. Define one original, self-contained contest problem with exact semantics, constraints, supported languages, and a machine-checkable InputSpec. The platform currently uses a normalized exact-output comparator and has no generated special judge, so set outputMode to EXACT and define exactly one canonical output for every legal input. If a mathematical task naturally has multiple valid answers, add an explicit deterministic tie-break (for example lexicographically smallest indices); never say that any valid answer, any pair, any order, or multiple answers are accepted. In InputSpec, repeat=1 means exactly one line, repeat=n means one or more lines, and repeat=* means zero or more lines; repeat=n is not a binding to a variable named n. For every sample, manually count lines and tokens against InputSpec, and never put multiple tokens on a line whose rule declares one token. Include two to five distinct legal sample inputs. Ensure every sample input matches InputSpec before returning. problemKey is an internal slug: use only lowercase ASCII letters, digits, and single hyphens, with no spaces, punctuation, or non-ASCII characters (for example a-plus-b).",
            "statement_samples": common + "Act as the statement and sample editor. Check and refine the candidate statement, outputMode, input/output rules, constraints, and two to five samples. The platform compares normalized output exactly, so preserve outputMode EXACT and rewrite any non-canonical or any-valid-answer rule into one deterministic tie-break. In InputSpec, repeat=1 means exactly one line, repeat=n means one or more lines, and repeat=* means zero or more lines; manually count every sample line and token against those rules. Ensure every sample input matches the complete InputSpec. Keep problemKey as a lowercase ASCII hyphen slug (for example a-plus-b). Do not add hidden tests or official answers.",
            "solution_plan": common + "Act as the algorithm and proof agent. Derive an implementable algorithm, a convincing correctness proof, tight complexity bounds, and concrete pitfalls. Reject ideas whose constraints do not match the intended complexity.",
            "correctness_evidence": common + "Use timeless descriptions of checks and their limits. Do not state "
                "whether results are already available. Return two or three concise evidence entries. Include a mathematical "
                "invariant or independent algorithm with independentFromSolutions=true. Describe planned checks, "
                "not completed runs. The platform will run the validator and compare PRIMARY and INDEPENDENT "
                "outputs on the same tests. Do not emit source code. " + EVIDENCE_RULES,
            "validator": common + "Act as a strict input-validator author. Produce a complete standalone C++17 validator that reads one complete test input, exits 0 only for legal input, and never prints a solution answer. Enforce every structural and semantic input rule.",
            "primary_solutions": common + "Act as the primary reference-solution agent. Produce exactly one complete compilable PRIMARY source for every requested language. Sources must implement the exact canonical output contract in outputMode EXACT, including every stated tie-break, read the stated input, and print only the required output. Do not include expected outputs in JSON.",
            "independent_solutions": common + "Act as an independent reference-solution agent. Produce exactly one complete compilable INDEPENDENT source for every requested language, using a separately reasoned implementation. Implement the exact canonical output contract in outputMode EXACT, including all deterministic tie-breaks, so its normalized output agrees with another correct implementation. The PRIMARY source is intentionally withheld from this stage; do not ask for it, copy it, or rely on source-level comparison. Re-derive the algorithm and, when the problem permits, choose a materially different implementation strategy or control/data flow from the most obvious approach. Even for a simple problem, ensure the returned source is not byte-for-byte identical to another role's source; comments or whitespace alone are not sufficient. Never include expected outputs.",
            "test_plan": common + "Design exactly the requested number of distinct legal cases obeying InputSpec. Cover at least three risk categories and include meaningful boundaries. The entire response must fit the output budget. Never enumerate huge inputs. For literal inputData use small representative sizes, at most 128 tokens per case where legal. Check uniqueness against every other case and sample after whitespace normalization. Give concise rationales. Never output expected answers.",
            "review": common + (
                "Act as the independent contest jury. Review semantics, samples, exact output uniqueness, "
                "algorithm, evidence, input validator, solutions and coverage. Accept only a coherent package. "
                "Do not request an output checker or an external oracle. Do not assume unexecuted checks passed. "
                "Return a concise verdict only. For approval set approved=true, issues=[], repairGuidance='', "
                "repairTargets=[]. For rejection set approved=false, name at least one affected repair target, "
                "give one actionable issue per defect and nonempty repairGuidance. Never include deliberations "
                "or discarded objections. "
                f"At most {MAX_REVIEW_ISSUES} issues, {MAX_REVIEW_ISSUE} characters per issue and "
                f"{MAX_REVIEW_GUIDANCE} characters for repairGuidance."
            ),
            "repair": common + "Act as a senior contest editor applying a bounded patch to a rejected candidate package. repairTargets is authoritative. Return only the replacement top-level fields selected by repairTargets, exactly matching the supplied response schema; never echo the full package or unchanged source files. Preserve valid intent and all unaffected fields. Keep outputMode EXACT and make outputDescription define one canonical output per legal input; add a deterministic tie-break instead of permitting arbitrary or multiple outputs. Keep problemKey as a lowercase ASCII hyphen slug, keep two to five samples, preserve the complete requested language matrix when SOLUTIONS is selected, preserve the exact requested test count when TEST_CASES is selected, and never include official answers.",
        }
        try:
            return prompts[stage]
        except KeyError as exc:
            raise ValueError(f"unknown problem workflow stage: {stage}") from exc

    @staticmethod
    def _input_spec_schema() -> dict[str, Any]:
        token = {
            "type": "object", "additionalProperties": False,
            "properties": {
                "type": {"type": "string", "enum": ["INT", "LONG", "FLOAT", "STRING"]},
                "min": {"type": ["integer", "null"]}, "max": {"type": ["integer", "null"]},
            }, "required": ["type", "min", "max"],
        }
        line = {
            "type": "object", "additionalProperties": False,
            "properties": {"repeat": {"type": "string", "enum": ["1", "n", "*"]},
                           "arrayLengthFrom": {"type": ["string", "null"]},
                           "tokens": {"type": "array", "items": token}},
            "required": ["repeat", "tokens", "arrayLengthFrom"],
        }
        return {
            "type": "object", "additionalProperties": False,
            "properties": {
                "version": {"type": "integer", "enum": [3]},
                "lines": {"type": "array", "items": line},
                "maxTotalTokens": {"type": ["integer", "null"]},
                "maxBytes": {"type": ["integer", "null"]},
                "semanticRules": {"type": "array", "items": {"type": "string"}},
            }, "required": ["version", "lines", "maxTotalTokens", "maxBytes", "semanticRules"],
        }

    @classmethod
    def _draft_schema(cls, inputs_only: bool = False) -> dict[str, Any]:
        sample = {
            "type": "object", "additionalProperties": False,
            "properties": {"inputData": {"type": "string"}, "outputData": {"type": "string"}},
            "required": ["inputData", "outputData"],
        }
        problem = {
            "type": "object", "additionalProperties": False,
            "properties": {
                # Normalize title-like keys locally before strict Java validation.
                "problemKey": {"type": "string", "minLength": 1, "maxLength": 64}, "title": {"type": "string"},
                "statementFormat": {"type": "string", "enum": ["MARKDOWN", "PLAIN", "LATEX"]},
                "statementContent": {"type": "string"}, "description": {"type": "string"},
                "inputDescription": {"type": "string"}, "outputDescription": {"type": "string"},
                "outputMode": {"type": "string", "enum": ["EXACT"]},
                "constraints": {"type": "string"}, "sampleInput": {"type": "string"},
                "sampleOutput": {"type": "string"}, "samples": {"type": "array", "items": sample},
                "timeLimitMs": {"type": "integer"}, "memoryLimitMb": {"type": "integer"},
                "supportedLanguages": {"type": "array", "items": {"type": "string"}},
                "difficulty": {"type": "string", "enum": ["EASY", "MEDIUM", "HARD"]},
                "tags": {"type": "array", "items": {"type": "string"}},
            }, "required": ["problemKey", "title", "statementFormat", "statementContent", "description", "inputDescription", "outputDescription", "outputMode", "constraints", "sampleInput", "sampleOutput", "samples", "timeLimitMs", "memoryLimitMb", "supportedLanguages", "difficulty", "tags"],
        }
        if inputs_only:
            for obj, key in ((sample, "outputData"), (problem, "sampleOutput"), (problem, "sampleInput")):
                del obj["properties"][key]
                obj["required"].remove(key)
        return {"type": "object", "additionalProperties": False, "properties": {"problem": problem, "inputSpec": cls._input_spec_schema()}, "required": ["problem", "inputSpec"]}

    @staticmethod
    def _validator_schema() -> dict[str, Any]:
        return {"type": "object", "additionalProperties": False, "properties": {"language": {"type": "string", "enum": ["CPP17"]}, "sourceCode": {"type": "string"}, "explanation": {"type": "string"}}, "required": ["language", "sourceCode", "explanation"]}

    @staticmethod
    def _plan_schema() -> dict[str, Any]:
        return {"type": "object", "additionalProperties": False, "properties": {"algorithm": {"type": "string"}, "proof": {"type": "string"}, "complexity": {"type": "string"}, "pitfalls": {"type": "array", "items": {"type": "string"}}}, "required": ["algorithm", "proof", "complexity", "pitfalls"]}

    @staticmethod
    def _evidence_schema() -> dict[str, Any]:
        item = {
            "type": "object", "additionalProperties": False,
            "properties": {
                "type": {"type": "string", "enum": ["EXECUTABLE_ORACLE", "INDEPENDENT_ALGORITHM", "MATHEMATICAL_INVARIANT", "HUMAN_REVIEW"]},
                "summary": {"type": "string"}, "scope": {"type": "string"},
                "independentFromSolutions": {"type": "boolean"}, "executable": {"type": "boolean"},
                "limitations": {"type": "array", "items": {"type": "string"}},
            }, "required": ["type", "summary", "scope", "independentFromSolutions", "executable", "limitations"],
        }
        return {"type": "object", "additionalProperties": False, "properties": {"evidence": {"type": "array", "items": item}}, "required": ["evidence"]}

    @staticmethod
    def _sources_schema(languages: tuple[str, ...], role: str | None = None) -> dict[str, Any]:
        roles = [role] if role is not None else ["PRIMARY", "INDEPENDENT"]
        count = len(languages) * len(roles)
        source = {"type": "object", "additionalProperties": False, "properties": {"language": {"type": "string", "enum": list(languages)}, "role": {"type": "string", "enum": roles}, "sourceCode": {"type": "string"}, "explanation": {"type": "string"}}, "required": ["language", "role", "sourceCode", "explanation"]}
        return {"type": "object", "additionalProperties": False, "properties": {"solutions": {"type": "array", "items": source, "minItems": count, "maxItems": count}}, "required": ["solutions"]}

    @staticmethod
    def _tests_schema() -> dict[str, Any]:
        case = {"type": "object", "additionalProperties": False, "properties": {"category": {"type": "string", "enum": ["MINIMUM", "MAXIMUM", "BOUNDARY", "NORMAL", "ADVERSARIAL", "RANDOM", "STRUCTURE"]}, "inputData": {"type": "string"}, "rationale": {"type": "string"}}, "required": ["category", "inputData", "rationale"]}
        return {"type": "object", "additionalProperties": False, "properties": {"testCases": {"type": "array", "items": case}}, "required": ["testCases"]}

    @staticmethod
    def _review_schema() -> dict[str, Any]:
        return {
            "type": "object",
            "additionalProperties": False,
            "properties": {
                "approved": {"type": "boolean"},
                "issues": {"type": "array", "maxItems": MAX_REVIEW_ISSUES,
                           "items": {"type": "string", "minLength": 1, "maxLength": MAX_REVIEW_ISSUE}},
                "repairGuidance": {"type": "string", "maxLength": MAX_REVIEW_GUIDANCE},
                "repairTargets": {
                    "type": "array",
                    "maxItems": len(ALLOWED_REPAIR_TARGETS),
                    "items": {"type": "string", "enum": sorted(ALLOWED_REPAIR_TARGETS)},
                },
            },
            "required": ["approved", "issues", "repairGuidance", "repairTargets"],
        }

    @classmethod
    def _repair_schema(
        cls,
        targets: tuple[str, ...],
        languages: tuple[str, ...],
    ) -> dict[str, Any]:
        draft = cls._draft_schema()["properties"]
        properties = {
            "problem": draft["problem"],
            "inputSpec": cls._input_spec_schema(),
            "solutionPlan": cls._plan_schema(),
            "correctnessEvidence": cls._evidence_schema()["properties"]["evidence"],
            "validator": cls._validator_schema(),
            "solutions": cls._sources_schema(languages)["properties"]["solutions"],
            "testCases": cls._tests_schema()["properties"]["testCases"],
        }
        fields = cls._repair_fields(targets)
        return {
            "type": "object",
            "additionalProperties": False,
            "properties": {field: properties[field] for field in fields},
            "required": list(fields),
        }

    @classmethod
    def _package_schema(cls, languages: tuple[str, ...]) -> dict[str, Any]:
        draft = cls._draft_schema()["properties"]
        source = cls._sources_schema(languages)["properties"]["solutions"]
        case = cls._tests_schema()["properties"]["testCases"]
        evidence = cls._evidence_schema()["properties"]["evidence"]
        return {"type": "object", "additionalProperties": False, "properties": {"problem": draft["problem"], "inputSpec": cls._input_spec_schema(), "solutionPlan": cls._plan_schema(), "correctnessEvidence": evidence, "validator": cls._validator_schema(), "solutions": source, "testCases": case}, "required": ["problem", "inputSpec", "solutionPlan", "correctnessEvidence", "validator", "solutions", "testCases"]}
