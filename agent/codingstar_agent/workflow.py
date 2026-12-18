from __future__ import annotations

from collections import Counter
from decimal import Decimal, InvalidOperation
import hashlib
import math
import re
import time
import unicodedata
from typing import Any, Callable

from .config import Settings
from .knowledge import current_retrieval_audit
from .invocation import workflow_deadline
from .llm_client import (
    InvocationBudget,
    LlmClient,
    LlmError,
    LlmUncertainError,
    ModelCallLimitError,
)
from .schemas import GenerateRequest


_JAVA_NON_BREAKING_SPACES = {0x00A0, 0x2007, 0x202F}
_INTEGER_PATTERN = re.compile(r"^[+-]?\d+$")
_FLOAT_PATTERN = re.compile(
    r"^[+-]?(?:(?:\d+(?:\.\d*)?)|(?:\.\d+))(?:[eE][+-]?\d+)?$"
)
_JAVA_REGEX_WHITESPACE = re.compile(r"[ \t\n\x0b\f\r]+")
_REPAIR_GUIDANCE = {
    "ADDITIONAL_REQUIREMENT": "Satisfy every teacher-provided additional requirement.",
    "CATEGORY_MISMATCH": "Make the input genuinely represent its assigned category.",
    "CATEGORY_QUOTA": "Use only a requested deficit category and respect its remaining count.",
    "COVERAGE_MISMATCH": "Exercise the target focus and covered risks from the plan.",
    "DUPLICATE_INPUT": "Produce a materially distinct input, including after canonicalization.",
    "EMPTY_INPUT": "Provide every input line required by InputSpec.",
    "INVALID_UTF8": "Return text that can be encoded as valid UTF-8.",
    "LINE_COUNT": "Match the required and repeated InputSpec line structure.",
    "MAX_BYTES": "Keep the complete input within every configured byte limit.",
    "MAX_TOTAL_TOKENS": "Keep the complete input within the total token limit.",
    "NO_STDIN": "Return exactly the empty string for this no-stdin problem.",
    "REDUNDANT_COVERAGE": "Choose values that add distinct coverage within the current batch.",
    "SEMANTIC_RULE": "Satisfy every semantic constraint stated by the problem and InputSpec.",
    "STRUCTURE_INVALID": "Match the problem's complete standard-input structure.",
    "TOKEN_COUNT": "Use exactly the required token count on every line.",
    "TOKEN_VALUE": "Use token types and values within every declared bound.",
}


def normalize_line_endings(value: str) -> str:
    return value.replace("\r\n", "\n").replace("\r", "\n")


def _java_is_whitespace(character: str) -> bool:
    code_point = ord(character)
    if 0x0009 <= code_point <= 0x000D or 0x001C <= code_point <= 0x001F:
        return True
    return (
        unicodedata.category(character) in {"Zs", "Zl", "Zp"}
        and code_point not in _JAVA_NON_BREAKING_SPACES
    )


def java_strip_trailing(value: str) -> str:
    end = len(value)
    while end > 0 and _java_is_whitespace(value[end - 1]):
        end -= 1
    return value[:end]


def canonicalize_for_duplicate_check(value: str) -> str:
    return java_strip_trailing(normalize_line_endings(value)) + "\n"


def canonical_input_hash(value: str) -> str:
    canonical = canonicalize_for_duplicate_check(value)
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()


def _is_empty_sample(value: str) -> bool:
    return not java_strip_trailing(normalize_line_endings(value))


class GenerationWorkflow:
    def __init__(
        self,
        client: LlmClient,
        settings: Settings,
        *,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self._client = client
        self._settings = settings
        self._clock = clock

    def run(self, value: GenerateRequest) -> dict[str, Any]:
        started = self._clock()
        max_rounds = self._settings.llm_workflow_max_rounds
        max_calls = 3 + 2 * max_rounds
        budget = InvocationBudget(
            deadline=workflow_deadline(started, self._settings.llm_workflow_timeout_seconds),
            max_stage_calls=max_calls,
            max_model_calls=max_calls,
            clock=self._clock,
        )
        approved: list[dict[str, Any]] = []
        seen_hashes = self._initial_hashes(value)
        rejection_counts: Counter[str] = Counter()
        metrics: Counter[str] = Counter()
        repair_rounds = 0
        deadline_reached = False
        call_limit_reached = False
        workflow_failure: str | None = None
        failure_summaries: list[dict[str, Any]] = []
        planned_counts: dict[str, int] = {}

        try:
            budget.knowledge = self._client.retrieve_knowledge(value, budget.remaining())
            current_retrieval_audit.set(budget.knowledge.audit())
            plan = self._client.plan(value, budget)
            planned_targets = plan["targets"]
            global_guidance = plan["globalGuidance"]
            planned_counts = {
                target["category"]: target["count"]
                for target in planned_targets
            }
            generated = self._client.generate_candidates(value, plan, budget)["testCases"]
            metrics["generated"] += len(generated)
            pending, local_failures = self._filter_candidates(
                value,
                generated,
                planned_counts,
                approved,
                seen_hashes,
            )
            metrics["localAccepted"] += len(pending)
            self._record_failures(local_failures, failure_summaries, rejection_counts)
            approved.extend(
                self._review(
                    value,
                    pending,
                    plan,
                    budget,
                    failure_summaries,
                    rejection_counts,
                    metrics,
                )
            )

            for round_number in range(1, max_rounds + 1):
                targets = self._deficit_targets(planned_targets, approved)
                if not targets:
                    break
                repair_rounds = round_number
                repaired = self._client.repair_candidates(
                    value,
                    targets,
                    global_guidance,
                    self._compact_failures(failure_summaries, targets),
                    round_number,
                    budget,
                )["testCases"]
                metrics["generated"] += len(repaired)
                pending, local_failures = self._filter_candidates(
                    value,
                    repaired,
                    {target["category"]: target["count"] for target in targets},
                    [],
                    seen_hashes,
                )
                metrics["localAccepted"] += len(pending)
                self._record_failures(local_failures, failure_summaries, rejection_counts)
                approved.extend(
                    self._review(
                        value,
                        pending,
                        plan,
                        budget,
                        failure_summaries,
                        rejection_counts,
                        metrics,
                    )
                )
        except LlmUncertainError:
            raise
        except ModelCallLimitError:
            call_limit_reached = True
            workflow_failure = "MODEL_CALL_LIMIT_REACHED"
            if not approved:
                raise
        except LlmError:
            workflow_failure = "LLM_STAGE_FAILED"
            if not approved:
                raise

        if budget.expired():
            deadline_reached = True
            if workflow_failure is None:
                workflow_failure = "DEADLINE_REACHED"
        approved = approved[: value.generation.case_count]
        if not approved:
            raise LlmError("workflow produced no reviewer-approved test inputs")
        if len(approved) < value.generation.case_count and workflow_failure is None:
            workflow_failure = "REPAIR_ROUNDS_EXHAUSTED"
        completed = (
            len(approved) == value.generation.case_count
            and not deadline_reached
            and not call_limit_reached
            and workflow_failure is None
        )
        truncated = not completed
        return {
            "testCases": approved,
            "_meta": {
                "prompt": "workflow-v1: planner/generator/local-validator/reviewer/repair",
                "promptTokens": budget.prompt_tokens if budget.saw_prompt_usage else None,
                "completionTokens": budget.completion_tokens if budget.saw_completion_usage else None,
                "durationMs": max(0, int((self._clock() - started) * 1000)),
                "retrieval": budget.knowledge.audit(),
                "workflow": {
                    "version": "multi-role-v1",
                    "promptVersions": self._client.prompt_versions(),
                    "status": "COMPLETED" if completed else "PARTIAL",
                    "maxRepairRounds": max_rounds,
                    "repairRounds": repair_rounds,
                    "maxStageCalls": max_calls,
                    "stageCalls": budget.stage_calls,
                    "maxModelCalls": max_calls,
                    "modelCalls": budget.model_calls,
                    "stageCallCounts": {
                        stage: budget.stage_call_counts.get(stage, 0)
                        for stage in ("planner", "generator", "reviewer", "repair")
                    },
                    'attempts': list(budget.attempts),
                    "generatedCount": metrics["generated"],
                    "localAcceptedCount": metrics["localAccepted"],
                    "reviewedCount": metrics["reviewed"],
                    "approvedCount": len(approved),
                    "rejectedCount": sum(rejection_counts.values()),
                    "rejectionReasons": dict(sorted(rejection_counts.items())),
                    "truncated": truncated,
                    "deadlineReached": deadline_reached,
                    "callLimitReached": call_limit_reached,
                    "workflowFailure": workflow_failure,
                },
            },
        }

    def _review(
        self,
        value: GenerateRequest,
        candidates: list[dict[str, Any]],
        plan: dict[str, Any],
        budget: InvocationBudget,
        failure_summaries: list[dict[str, Any]],
        rejection_counts: Counter[str],
        metrics: Counter[str],
    ) -> list[dict[str, Any]]:
        if not candidates:
            return []
        results = self._client.review_candidates(
            value,
            candidates,
            plan,
            budget,
        )["results"]
        metrics["reviewed"] += len(candidates)
        approved: list[dict[str, Any]] = []
        rejected: list[dict[str, Any]] = []
        for result in results:
            candidate = candidates[result["index"]]
            if result["valid"]:
                approved.append(candidate)
                continue
            violations = result["violations"]
            rejected.append(
                {
                    "category": candidate["category"],
                    "violations": violations,
                    "reason": result["reason"],
                    "repairInstruction": self._repair_instruction(violations),
                }
            )
        self._record_failures(rejected, failure_summaries, rejection_counts)
        return approved

    def _filter_candidates(
        self,
        value: GenerateRequest,
        candidates: list[dict[str, Any]],
        target_counts: dict[str, int],
        already_approved: list[dict[str, Any]],
        seen_hashes: set[str],
    ) -> tuple[list[dict[str, Any]], list[dict[str, Any]]]:
        used = Counter(candidate["category"] for candidate in already_approved)
        accepted: list[dict[str, Any]] = []
        failures: list[dict[str, Any]] = []
        for candidate in candidates:
            category = candidate["category"]
            if category not in target_counts or used[category] >= target_counts[category]:
                failures.append(self._local_failure(category, "CATEGORY_QUOTA"))
                continue
            input_data = normalize_line_endings(candidate["inputData"])
            try:
                input_hash = canonical_input_hash(input_data)
            except UnicodeEncodeError:
                failures.append(self._local_failure(category, "INVALID_UTF8"))
                continue
            if input_hash in seen_hashes:
                failures.append(self._local_failure(category, "DUPLICATE_INPUT"))
                continue
            seen_hashes.add(input_hash)
            violations = _validate_input(
                input_data,
                value,
                self._settings.max_candidate_input_bytes,
            )
            if violations:
                failures.extend(self._local_failure(category, code) for code in violations)
                continue
            accepted.append(
                {
                    "category": category,
                    "inputData": input_data,
                    "explanation": candidate["explanation"],
                    "coveredRisks": candidate["coveredRisks"],
                }
            )
            used[category] += 1
        return accepted, failures

    @staticmethod
    def _initial_hashes(value: GenerateRequest) -> set[str]:
        hashes = set(value.existing_summary.input_hashes)
        if not _is_empty_sample(value.problem.sample_input):
            hashes.add(canonical_input_hash(value.problem.sample_input))
        return hashes

    @staticmethod
    def _deficit_targets(
        planned_targets: list[dict[str, Any]],
        approved: list[dict[str, Any]],
    ) -> list[dict[str, Any]]:
        current = Counter(candidate["category"] for candidate in approved)
        return [
            {
                **target,
                "count": target["count"] - current[target["category"]],
            }
            for target in planned_targets
            if current[target["category"]] < target["count"]
        ]

    @staticmethod
    def _local_failure(category: str, code: str) -> dict[str, Any]:
        return {
            "category": category,
            "violations": [code],
            "reason": f"deterministic validation rejected the candidate: {code}",
            "repairInstruction": GenerationWorkflow._repair_instruction([code]),
        }

    @staticmethod
    def _repair_instruction(violations: list[str]) -> str:
        unique_codes = sorted(set(violations))
        codes = ", ".join(unique_codes)
        corrections = " ".join(
            _REPAIR_GUIDANCE.get(code, f"Resolve the {code} rejection.")
            for code in unique_codes
        )
        return (
            f"Generate a distinct replacement. Rejection codes: {codes}. "
            f"Required corrections: {corrections}"
        )[:500]

    @staticmethod
    def _record_failures(
        failures: list[dict[str, Any]],
        summaries: list[dict[str, Any]],
        counts: Counter[str],
    ) -> None:
        summaries.extend(failures)
        for failure in failures:
            for code in failure["violations"]:
                counts[code] += 1

    @staticmethod
    def _compact_failures(
        failures: list[dict[str, Any]],
        targets: list[dict[str, Any]],
    ) -> list[dict[str, Any]]:
        target_categories = [target["category"] for target in targets]
        target_set = set(target_categories)
        newest = [
            failure
            for failure in reversed(failures)
            if failure["category"] in target_set
        ]
        compact: list[dict[str, Any]] = []
        seen: set[tuple[str, tuple[str, ...]]] = set()

        def add(failure: dict[str, Any]) -> None:
            violations = tuple(sorted(set(failure["violations"])))
            key = (failure["category"], violations)
            if key in seen or len(compact) >= 20:
                return
            seen.add(key)
            compact.append(
                {
                    "category": failure["category"],
                    "violations": list(violations),
                    "repairInstruction": GenerationWorkflow._repair_instruction(list(violations)),
                }
            )

        for category in target_categories:
            representative = next(
                (failure for failure in newest if failure["category"] == category),
                None,
            )
            if representative is not None:
                add(representative)
        for failure in newest:
            add(failure)
        return compact


def _is_no_stdin_problem(value: GenerateRequest) -> bool:
    spec = value.generation.input_spec
    return spec is not None and not spec["lines"] and _is_empty_sample(value.problem.sample_input)


def _validate_input(
    input_data: str,
    value: GenerateRequest,
    max_candidate_input_bytes: int = 65536,
) -> list[str]:
    spec = value.generation.input_spec
    if _is_no_stdin_problem(value):
        return [] if input_data == "" else ["NO_STDIN"]
    try:
        byte_length = len(input_data.encode("utf-8"))
    except UnicodeEncodeError:
        return ["INVALID_UTF8"]
    if byte_length > max_candidate_input_bytes:
        return ["MAX_BYTES"]
    if spec is None:
        return []
    minimum_lines = sum(0 if rule["repeat"] == "*" else 1 for rule in spec["lines"])
    if input_data == "" and minimum_lines > 0:
        return ["EMPTY_INPUT"]

    violations: list[str] = []
    if spec["maxBytes"] is not None and byte_length > spec["maxBytes"]:
        violations.append("MAX_BYTES")
    if input_data == "":
        lines: list[str] = []
    else:
        normalized = normalize_line_endings(input_data)
        raw_lines = normalized.split("\n")
        if raw_lines and raw_lines[-1] == "":
            raw_lines.pop()
        lines = raw_lines
    total_tokens = sum(len(_java_tokenize(line)) for line in lines)
    if spec["maxTotalTokens"] is not None and total_tokens > spec["maxTotalTokens"]:
        violations.append("MAX_TOTAL_TOKENS")
    violations.extend(_validate_lines(lines, spec["lines"]))
    return list(dict.fromkeys(violations))


def _fixed_widths(lines, rules):
    bindings = {}
    for index, (line, rule) in enumerate(zip(lines, rules)):
        if rule["repeat"] != "1":
            break
        tokens = rule["tokens"]
        values = _java_tokenize(line)
        ref = tokens[0].get("countRef") if tokens else None
        width = bindings.get(ref) if ref else len(tokens)
        yield index, values, tokens, width, ref
        for value, token in zip(values, tokens):
            if token.get("name") and _valid_token(value, token):
                bindings[token["name"]] = int(value)


def _validate_lines(lines: list[str], rules: list[dict[str, Any]]) -> list[str]:
    if any(t.get("countRef") for r in rules for t in r["tokens"]):
        consumed = 0
        for index, values, tokens, width, ref in _fixed_widths(lines, rules):
            if width is None or width < 0:
                return ["TOKEN_VALUE"]
            if len(values) != width:
                return ["TOKEN_COUNT"]
            if any(not _valid_token(value, tokens[0 if ref else i]) for i, value in enumerate(values)):
                return ["TOKEN_VALUE"]
            consumed = index + 1
        lines, rules = lines[consumed:], rules[consumed:]
    if not rules:
        return [] if not lines else ["LINE_COUNT"]

    line_count = len(lines)
    states: list[tuple[str, ...] | None] = [None] * (line_count + 1)
    states[0] = ()
    for rule in rules:
        repeat = rule["repeat"]
        if repeat == "1":
            next_states: list[tuple[str, ...] | None] = [None] * (line_count + 1)
            for position in range(line_count):
                if states[position] is not None:
                    next_states[position + 1] = _append_errors(
                        states[position],
                        _validate_line(lines[position], rule["tokens"]),
                    )
            states = next_states
            continue

        next_states = [None] * (line_count + 1)
        if repeat == "*":
            next_states[0] = states[0]
        for position in range(1, line_count + 1):
            line_errors = _validate_line(lines[position - 1], rule["tokens"])
            first = _append_errors(states[position - 1], line_errors)
            more = _append_errors(next_states[position - 1], line_errors)
            next_states[position] = _best_errors(first, more)
            if repeat == "*":
                next_states[position] = _best_errors(next_states[position], states[position])
        states = next_states

    result = states[line_count]
    if result is None:
        return ["LINE_COUNT"]
    return list(dict.fromkeys(result))


def _append_errors(
    existing: tuple[str, ...] | None,
    added: list[str],
) -> tuple[str, ...] | None:
    if existing is None:
        return None
    return tuple(dict.fromkeys((*existing, *added)))


def _best_errors(
    left: tuple[str, ...] | None,
    right: tuple[str, ...] | None,
) -> tuple[str, ...] | None:
    if left is None:
        return right
    if right is None:
        return left
    return min((left, right), key=lambda errors: (len(errors), errors))


def _java_trim(value: str) -> str:
    start = 0
    end = len(value)
    while start < end and ord(value[start]) <= 0x20:
        start += 1
    while end > start and ord(value[end - 1]) <= 0x20:
        end -= 1
    return value[start:end]


def _java_tokenize(line: str) -> list[str]:
    trimmed = _java_trim(line)
    return [] if not trimmed else _JAVA_REGEX_WHITESPACE.split(trimmed)


def _validate_line(line: str, rules: list[dict[str, Any]]) -> list[str]:
    tokens = _java_tokenize(line)
    if len(tokens) != len(rules):
        return ["TOKEN_COUNT"]
    violations: list[str] = []
    for token, rule in zip(tokens, rules):
        if not _valid_token(token, rule):
            violations.append("TOKEN_VALUE")
    return violations


def _valid_token(value: str, rule: dict[str, Any]) -> bool:
    token_type = rule["type"]
    minimum = rule["min"]
    maximum = rule["max"]
    if token_type in {"INT", "LONG"}:
        if not _INTEGER_PATTERN.fullmatch(value):
            return False
        try:
            parsed = int(value)
        except ValueError:
            return False
        lower = -(2**31) if token_type == "INT" else -(2**63)
        upper = 2**31 - 1 if token_type == "INT" else 2**63 - 1
        return lower <= parsed <= upper and _within_range(parsed, minimum, maximum)
    if token_type == "FLOAT":
        if not _FLOAT_PATTERN.fullmatch(value):
            return False
        try:
            parsed = Decimal(value)
            finite_float = float(parsed)
        except (InvalidOperation, OverflowError, ValueError):
            return False
        return (
            parsed.is_finite()
            and math.isfinite(finite_float)
            and (minimum is None or parsed >= Decimal(minimum))
            and (maximum is None or parsed <= Decimal(maximum))
        )
    if token_type == "STRING":
        return _within_range(len(value), minimum, maximum)
    return False


def _within_range(value: float | int, minimum: int | None, maximum: int | None) -> bool:
    return (minimum is None or value >= minimum) and (maximum is None or value <= maximum)
