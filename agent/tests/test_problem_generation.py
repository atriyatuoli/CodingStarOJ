from __future__ import annotations

import json
import unittest

from codingstar_agent.problem_schemas import (
    PROBLEM_KEY_REGEX,
    ProblemGenerationRequest,
    ProblemRepairRequest,
    ValidationError,
    canonical_input,
    normalize_generated_problem_key,
    normalize_problem_key_in_candidate,
    validate_correctness_evidence,
    validate_problem_draft,
    validate_review,
    validate_solution_sources,
    validate_test_cases,
)
from codingstar_agent.problem_workflow import ProblemGenerationWorkflow
from codingstar_agent.workflow import canonicalize_for_duplicate_check
from codingstar_agent.config import Settings


def request_payload() -> dict:
    return {
        "request": {
            "topicHint": "interval operations with a non-trivial invariant",
            "difficulty": "MEDIUM",
            "targetLanguages": ["CPP17", "JAVA21"],
            "testCaseCount": 8,
            "additionalRequirements": "include proof and at least three boundary categories",
            "seed": 7,
        }
    }


def samples_payload() -> list[dict[str, str]]:
    return [
        {"inputData": "1\n", "outputData": "1\n"},
        {"inputData": "2\n", "outputData": "2\n"},
    ]


def draft_payload(title: str = "Interval Signal") -> dict:
    samples = samples_payload()
    return {
        "problem": {
            "problemKey": "interval-signal",
            "title": title,
            "statementFormat": "MARKDOWN",
            "statementContent": "# Interval Signal\n\nSolve the problem.",
            "description": "Given a sequence, answer interval queries.",
            "inputDescription": "The input contains integers.",
            "outputDescription": "Print the one canonical answer.",
            "outputMode": "EXACT",
            "constraints": "1 <= n <= 100",
            "sampleInput": samples[0]["inputData"],
            "sampleOutput": samples[0]["outputData"],
            "samples": samples,
            "timeLimitMs": 1000,
            "memoryLimitMb": 256,
            "supportedLanguages": ["CPP17", "JAVA21"],
            "difficulty": "MEDIUM",
            "tags": ["ALGORITHM_PREFIX_SUM"],
        },
        "inputSpec": {
            "lines": [{"repeat": "1", "tokens": [{"type": "INT", "min": 1, "max": 100}]}],
            "maxTotalTokens": 1,
            "maxBytes": 32,
            "semanticRules": [],
        },
    }


def plan_payload() -> dict:
    return {
        "algorithm": "Use the invariant maintained by the interval sweep.",
        "proof": "Every update preserves the invariant and every answer follows from it.",
        "complexity": "O(n log n) time and O(n) memory.",
        "pitfalls": ["Use 64-bit arithmetic."],
    }


def evidence_payload() -> dict:
    return {
        "evidence": [{
            "type": "EXECUTABLE_ORACLE",
            "summary": "A separately maintained small-input checker enumerates all states.",
            "scope": "All inputs with n <= 8.",
            "independentFromSolutions": True,
            "executable": True,
            "limitations": ["Large inputs are covered by the proof and differential checks."],
        }]
    }


def validator_payload() -> dict:
    return {
        "language": "CPP17",
        "sourceCode": "#include <iostream>\nint main(){return 0;}\n",
        "explanation": "Checks the complete input structure and semantic bounds.",
    }


def source(language: str, role: str) -> dict:
    suffix = "primary" if role == "PRIMARY" else "independent"
    return {
        "language": language,
        "role": role,
        "sourceCode": f"// {language} {suffix}\nint main(){{return 0;}}",
        "explanation": f"{role.lower()} implementation for {language}",
    }


def primary_payload() -> dict:
    return {"solutions": [source("CPP17", "PRIMARY"), source("JAVA21", "PRIMARY")]}


def independent_payload() -> dict:
    return {"solutions": [source("CPP17", "INDEPENDENT"), source("JAVA21", "INDEPENDENT")]}


def sources_payload() -> dict:
    return {"solutions": primary_payload()["solutions"] + independent_payload()["solutions"]}


def tests_payload() -> dict:
    return {
        "testCases": [
            {"category": category, "inputData": f"{index + 3}\n", "rationale": f"case {index + 1}"}
            for index, category in enumerate([
                "MINIMUM", "MAXIMUM", "BOUNDARY", "NORMAL", "ADVERSARIAL", "RANDOM", "STRUCTURE", "BOUNDARY"
            ])
        ]
    }


def package_payload() -> dict:
    draft = draft_payload()
    return {
        "problem": draft["problem"],
        "inputSpec": draft["inputSpec"],
        "solutionPlan": plan_payload(),
        "correctnessEvidence": evidence_payload()["evidence"],
        "validator": validator_payload(),
        "solutions": sources_payload()["solutions"],
        "testCases": tests_payload()["testCases"],
    }


def repair_request_payload(targets: list[str] | None = None) -> dict:
    return {
        "request": request_payload()["request"],
        "package": package_payload(),
        "feedback": {
            "issues": ["Deterministic sandbox execution found a public sample mismatch."],
            "repairGuidance": "Recompute every sample and keep the statement explanation consistent.",
            "repairTargets": targets or ["DRAFT", "SOLUTIONS"],
        },
    }


def review_payload(approved: bool = True, targets: list[str] | None = None) -> dict:
    return {
        "approved": approved,
        "issues": [] if approved else ["sample mismatch"],
        "repairGuidance": "" if approved else "Repair only the affected fields.",
        "repairTargets": [] if approved else (targets or ["DRAFT"]),
    }


class FakeClient:
    def __init__(self, responses: list[dict]) -> None:
        self.responses = iter(responses)
        self.stages: list[str] = []
        self.payloads: list[dict] = []
        self.invoke_options: list[dict] = []

    def _role_payload(self, system_prompt, data, schema_name, schema, structured, seed):
        self.payloads.append({
            "schemaName": schema_name,
            "systemPrompt": system_prompt,
            "data": data,
        })
        return {"stage": schema_name}

    def _invoke_stage(self, stage, payload_builder, validator, budget, **kwargs):
        budget.begin_stage(stage)
        self.stages.append(stage)
        self.invoke_options.append(dict(kwargs))
        # Build the same JSON-safe role payload that the real client would send,
        # so workflow tests can assert that sensitive stage inputs are isolated.
        payload_builder(False)
        raw = next(self.responses)
        return validator(raw)

    @staticmethod
    def prompt_versions() -> dict[str, str]:
        return {}


class ProblemGenerationTests(unittest.TestCase):
    def settings(self) -> Settings:
        return Settings(
            host="127.0.0.1", port=8001, agent_api_token="x", llm_base_url="x",
            llm_api_key="x", llm_model="test", llm_timeout_seconds=5,
            llm_max_response_bytes=1024 * 1024, llm_structured_output=True,
            llm_problem_stage_timeout_seconds=123,
            llm_workflow_timeout_seconds=30, llm_workflow_max_rounds=2,
            llm_workflow_max_parallel_stages=1,
            llm_workflow_max_validation_retries=1,
        )

    def test_request_is_strict_and_bounded(self) -> None:
        parsed = ProblemGenerationRequest.from_json(request_payload())
        self.assertEqual(parsed.target_languages, ("CPP17", "JAVA21"))
        oversized = request_payload()
        oversized["request"]["testCaseCount"] = 7
        with self.assertRaisesRegex(ValidationError, "between 8"):
            ProblemGenerationRequest.from_json(oversized)

    def test_draft_rejects_unknown_or_official_answer_fields(self) -> None:
        value = draft_payload()
        value["problem"]["answer"] = "never trust this"
        with self.assertRaisesRegex(ValidationError, "forbidden official-answer"):
            validate_problem_draft(value)

    def test_problem_key_matches_java_contract(self) -> None:
        valid_keys = ("a", "a-plus-b", "abc123", "a1-b2-c3")
        for key in valid_keys:
            with self.subTest(key=key):
                value = draft_payload()
                value["problem"]["problemKey"] = key
                self.assertEqual(validate_problem_draft(value)["problem"]["problemKey"], key)

        invalid_keys = (
            "Bad Key With Spaces",
            "Bad-Key",
            "a_b",
            "a.b",
            "-a",
            "a-",
            "a--b",
            "a/b",
            "a b",
            "a\n-b",
        )
        for key in invalid_keys:
            with self.subTest(key=key):
                value = draft_payload()
                value["problem"]["problemKey"] = key
                with self.assertRaisesRegex(ValidationError, r"problem\.problemKey must match"):
                    validate_problem_draft(value)

        schema = ProblemGenerationWorkflow._draft_schema()
        self.assertNotIn(
            "pattern",
            schema["properties"]["problem"]["properties"]["problemKey"],
        )
        self.assertEqual(
            schema["properties"]["problem"]["properties"]["problemKey"]["type"],
            "string",
        )

    def test_role_and_retry_seeds_are_stable_but_distinct(self) -> None:
        request = ProblemGenerationRequest.from_json(request_payload())

        primary_seed = ProblemGenerationWorkflow._seed_from_data(
            {"request": request}, "primary_solutions", 0
        )
        independent_seed = ProblemGenerationWorkflow._seed_from_data(
            {"request": request}, "independent_solutions", 0
        )
        retry_seed = ProblemGenerationWorkflow._seed_from_data(
            {"request": request}, "independent_solutions", 1
        )

        self.assertIsNotNone(primary_seed)
        self.assertNotEqual(primary_seed, independent_seed)
        self.assertNotEqual(independent_seed, retry_seed)
        self.assertEqual(
            independent_seed,
            ProblemGenerationWorkflow._seed_from_data(
                {"request": request}, "independent_solutions", 0
            ),
        )

        no_seed = ProblemGenerationRequest.from_json(
            {"request": {**request_payload()["request"], "seed": None}}
        )
        self.assertIsNone(ProblemGenerationWorkflow._seed_from_data(no_seed, "primary_solutions", 0))

    def test_model_problem_key_is_normalized_only_at_workflow_boundary(self) -> None:
        self.assertEqual(normalize_generated_problem_key("A + B"), "a-b")
        self.assertEqual(normalize_generated_problem_key("Bad Key With Spaces"), "bad-key-with-spaces")
        self.assertEqual(normalize_generated_problem_key("a-plus-b"), "a-plus-b")

        # A non-ASCII-only title still gets a deterministic, valid identifier.
        chinese = normalize_generated_problem_key("区间信号", "区间信号")
        self.assertRegex(chinese, PROBLEM_KEY_REGEX)
        self.assertEqual(chinese, normalize_generated_problem_key("区间信号", "区间信号"))

        candidate = draft_payload()
        candidate["problem"]["problemKey"] = "区间信号"
        normalized = normalize_problem_key_in_candidate(candidate)
        self.assertEqual(normalized["problem"]["problemKey"], "interval-signal")
        # The helper must not mutate the model response object in place.
        self.assertEqual(candidate["problem"]["problemKey"], "区间信号")

    def test_closed_loop_accepts_title_like_model_problem_key(self) -> None:
        request = ProblemGenerationRequest.from_json(request_payload())
        first = draft_payload()
        first["problem"]["problemKey"] = "区间信号"
        second = draft_payload()
        second["problem"]["problemKey"] = "Interval Signal"
        client = FakeClient([
            first, second, plan_payload(), evidence_payload(), validator_payload(),
            primary_payload(), independent_payload(), tests_payload(), review_payload(),
        ])

        result = ProblemGenerationWorkflow(client, self.settings()).run(request)

        self.assertEqual(result["problem"]["problemKey"], "interval-signal")

    def test_draft_requires_two_to_five_samples_and_legacy_sync(self) -> None:
        value = draft_payload()
        value["problem"]["samples"] = [value["problem"]["samples"][0]]
        with self.assertRaisesRegex(ValidationError, "between 2 and 5"):
            validate_problem_draft(value)
        value = draft_payload()
        value["problem"]["sampleOutput"] = "mismatch\n"
        with self.assertRaisesRegex(ValidationError, "first sample"):
            validate_problem_draft(value)

    def test_draft_requires_exact_canonical_output_contract(self) -> None:
        value = draft_payload()
        value["problem"]["outputMode"] = "ANY"
        with self.assertRaisesRegex(ValidationError, r"outputMode must be EXACT"):
            validate_problem_draft(value)

        value = draft_payload()
        value["problem"]["outputDescription"] = (
            "If several pairs exist, any valid pair is accepted."
        )
        with self.assertRaisesRegex(ValidationError, r"canonical output"):
            validate_problem_draft(value)

    def test_draft_requires_non_blank_sample_outputs_like_java_protocol(self) -> None:
        for output_data in ("", "   ", "\n"):
            value = draft_payload()
            value["problem"]["samples"][1]["outputData"] = output_data
            with self.subTest(output_data=repr(output_data)):
                with self.assertRaisesRegex(ValidationError, r"samples\[1\]\.outputData must be a string"):
                    validate_problem_draft(value)
    def test_draft_rejects_sample_input_that_violates_input_spec(self) -> None:
        value = draft_payload()
        value["problem"]["samples"][1]["inputData"] = "2 3\n"

        with self.assertRaisesRegex(
            ValidationError,
            r"samples\[1\]\.inputData violates InputSpec: .*TOKEN_COUNT",
        ):
            validate_problem_draft(value)

    def test_sources_require_complete_language_role_matrix(self) -> None:
        value = primary_payload()
        with self.assertRaisesRegex(ValidationError, "exactly 4 entries"):
            validate_solution_sources(value, ("CPP17", "JAVA21"))

    def test_sources_reject_identical_primary_and_independent(self) -> None:
        value = sources_payload()
        value["solutions"][2]["sourceCode"] = value["solutions"][0]["sourceCode"]
        with self.assertRaisesRegex(ValidationError, "source must be different"):
            validate_solution_sources(value, ("CPP17", "JAVA21"))

    def test_correctness_evidence_requires_independent_executable_evidence(self) -> None:
        value = evidence_payload()
        value["evidence"][0]["independentFromSolutions"] = False
        with self.assertRaisesRegex(ValidationError, "independent"):
            validate_correctness_evidence(value)
        value = evidence_payload()
        value["evidence"][0]["executable"] = False
        with self.assertRaisesRegex(ValidationError, "executable"):
            validate_correctness_evidence(value)

    def test_tests_reject_java_canonical_duplicate_input_and_sample_collision(self) -> None:
        value = tests_payload()
        value["testCases"][1]["inputData"] = "3\r\n"
        with self.assertRaisesRegex(ValidationError, "duplicates"):
            validate_test_cases(value, 8)
        value = tests_payload()
        value["testCases"][0]["inputData"] = "1\r\n"
        with self.assertRaisesRegex(ValidationError, "sample duplicates"):
            validate_test_cases(value, 8, ("1\n", "2\n"))

    def test_new_workflow_canonicalization_matches_java_without_collapsing_structure(self) -> None:
        vectors = (
            ("1  2\r\n", "1  2\n"),
            ("1\n2 \r\n", "1\n2\n"),
            ("1\n\n", "1\n"),
            ("x\u00a0", "x\u00a0\n"),
        )
        for raw, expected in vectors:
            with self.subTest(raw=repr(raw)):
                self.assertEqual(canonical_input(raw), expected)
                self.assertEqual(canonical_input(raw), canonicalize_for_duplicate_check(raw))

        # Line boundaries and internal token spacing are meaningful to the
        # validator; only the Java duplicate-check-insignificant suffix may be
        # normalized.
        self.assertNotEqual(
            canonical_input("1 2\n3\n"),
            canonical_input("1\n2 3\n"),
        )

    def test_tests_reject_extra_or_missing_cases_instead_of_truncating(self) -> None:
        value = tests_payload()
        value["testCases"].append({"category": "NORMAL", "inputData": "99\n", "rationale": "extra"})
        with self.assertRaisesRegex(ValidationError, "exactly match"):
            validate_test_cases(value, 8)
    def test_tests_reject_input_that_violates_input_spec(self) -> None:
        value = tests_payload()
        value["testCases"][0]["inputData"] = "3 4\n"

        with self.assertRaisesRegex(ValidationError, r"testCases\[0\]\.inputData violates InputSpec: .*TOKEN_COUNT"):
            validate_test_cases(value, 8, input_spec=draft_payload()["inputSpec"])

    def test_closed_loop_returns_candidate_only_package(self) -> None:
        request = ProblemGenerationRequest.from_json(request_payload())
        client = FakeClient([
            draft_payload(), draft_payload(), plan_payload(), evidence_payload(), validator_payload(),
            primary_payload(), independent_payload(), tests_payload(), review_payload(),
        ])
        result = ProblemGenerationWorkflow(client, self.settings()).run(request)
        self.assertEqual(result["problem"]["problemKey"], "interval-signal")
        self.assertEqual(len(result["problem"]["samples"]), 2)
        self.assertEqual(len(result["solutions"]), 4)
        self.assertEqual(len(result["testCases"]), 8)
        self.assertTrue(result["_meta"]["candidateOnly"])
        self.assertFalse(result["_meta"]["containsOfficialAnswers"])
        self.assertNotIn("expectedOutput", result)
        self.assertEqual(client.stages, [
            "problem_draft", "statement_samples", "solution_plan", "correctness_evidence",
            "validator", "primary_solutions", "independent_solutions", "test_plan", "review",
        ])
        self.assertTrue(client.invoke_options)
        self.assertTrue(all(
            options["request_timeout_seconds"] == 123
            for options in client.invoke_options
        ))

        independent_payloads = [
            payload for payload in client.payloads
            if payload["schemaName"] == "xcpc_independent_solutions"
        ]
        self.assertEqual(len(independent_payloads), 1)
        independent_data = independent_payloads[0]["data"]
        self.assertNotIn("primarySolutions", independent_data)
        serialized_independent_data = json.dumps(independent_data, ensure_ascii=False)
        for primary_solution in primary_payload()["solutions"]:
            self.assertNotIn(primary_solution["sourceCode"], serialized_independent_data)

    def test_deterministic_repair_request_is_strict(self) -> None:
        parsed = ProblemRepairRequest.from_json(repair_request_payload())

        self.assertEqual(parsed.request.difficulty, "MEDIUM")
        self.assertEqual(parsed.repair_targets, ("DRAFT", "SOLUTIONS"))
        self.assertIn("sample mismatch", parsed.issues[0])

        invalid = repair_request_payload([])
        invalid["feedback"]["repairTargets"] = []
        with self.assertRaisesRegex(ValidationError, "repairTargets"):
            ProblemRepairRequest.from_json(invalid)

    def test_java_deterministic_feedback_triggers_targeted_repair_and_rereview(self) -> None:
        value = ProblemRepairRequest.from_json(repair_request_payload(["DRAFT"]))
        repaired = {
            "problem": draft_payload("Deterministically Repaired")["problem"],
            "inputSpec": draft_payload()["inputSpec"],
        }
        client = FakeClient([repaired, review_payload(True)])

        result = ProblemGenerationWorkflow(client, self.settings()).repair(value)

        self.assertEqual(result["problem"]["title"], "Deterministically Repaired")
        self.assertEqual(result["_meta"]["workflow"], "xcpc-problem-repair-v1")
        self.assertEqual(result["_meta"]["status"], "CANDIDATE_REPAIRED")
        self.assertEqual(client.stages, ["repair", "review"])
        repair_payload = client.payloads[0]["data"]
        self.assertTrue(repair_payload["deterministicFeedback"])
        self.assertEqual(repair_payload["repairTargets"], ["DRAFT"])
        self.assertNotIn("expectedOutput", json.dumps(repair_payload))

    def test_review_repair_is_bounded(self) -> None:
        request = ProblemGenerationRequest.from_json(request_payload())
        repaired = {
            "problem": draft_payload("Repaired")["problem"],
            "inputSpec": draft_payload()["inputSpec"],
        }
        client = FakeClient([
            draft_payload(), draft_payload(), plan_payload(), evidence_payload(), validator_payload(),
            primary_payload(), independent_payload(), tests_payload(), review_payload(False),
            repaired, review_payload(True),
        ])
        result = ProblemGenerationWorkflow(client, self.settings()).run(request)
        self.assertEqual(result["problem"]["title"], "Repaired")
        self.assertEqual(result["_meta"]["repairRounds"], 1)
        self.assertLessEqual(result["_meta"]["modelCalls"], result["_meta"]["maxCalls"])


    def test_review_requires_bounded_repair_targets(self) -> None:
        with self.assertRaisesRegex(ValidationError, "at least one repair target"):
            validate_review({
                "approved": False,
                "issues": ["semantic mismatch"],
                "repairGuidance": "fix it",
                "repairTargets": [],
            })
        with self.assertRaisesRegex(ValidationError, "must not request repairs"):
            validate_review({
                "approved": True,
                "issues": [],
                "repairGuidance": "",
                "repairTargets": ["DRAFT"],
            })

    def test_targeted_repair_preserves_unaffected_package_fields(self) -> None:
        request = ProblemGenerationRequest.from_json(request_payload())
        corrected_plan = plan_payload()
        corrected_plan["algorithm"] = "Corrected algorithm only."
        client = FakeClient([
            draft_payload(), draft_payload(), plan_payload(), evidence_payload(), validator_payload(),
            primary_payload(), independent_payload(), tests_payload(),
            review_payload(False, ["SOLUTION_PLAN"]),
            {"solutionPlan": corrected_plan},
            review_payload(True),
        ])

        result = ProblemGenerationWorkflow(client, self.settings()).run(request)

        self.assertEqual(result["solutionPlan"]["algorithm"], "Corrected algorithm only.")
        self.assertEqual(result["problem"], draft_payload()["problem"])
        self.assertEqual(result["validator"], validator_payload())
        self.assertEqual(result["solutions"], sources_payload()["solutions"])
        repair_payload = next(
            payload for payload in client.payloads if payload["schemaName"] == "xcpc_repair"
        )
        self.assertIn("repairTargets", repair_payload["data"])
        self.assertEqual(repair_payload["data"]["repairTargets"], ["SOLUTION_PLAN"])

    def test_invalid_draft_sample_gets_one_bounded_validation_retry(self) -> None:
        request = ProblemGenerationRequest.from_json(request_payload())
        invalid_draft = draft_payload()
        invalid_draft["problem"]["samples"][1]["inputData"] = "2 3\n"
        client = FakeClient([
            invalid_draft, draft_payload(), draft_payload(), plan_payload(), evidence_payload(),
            validator_payload(), primary_payload(), independent_payload(), tests_payload(),
            review_payload(),
        ])

        result = ProblemGenerationWorkflow(client, self.settings()).run(request)

        self.assertEqual(result["problem"]["samples"][1]["inputData"], "2\n")
        self.assertEqual(client.stages.count("problem_draft"), 2)
        retry_payloads = [
            payload for payload in client.payloads
            if payload["schemaName"] == "xcpc_problem_draft"
        ]
        self.assertEqual(len(retry_payloads), 2)
        self.assertIn("InputSpec", retry_payloads[1]["systemPrompt"])

    def test_invalid_test_plan_gets_one_bounded_validation_retry(self) -> None:
        request = ProblemGenerationRequest.from_json(request_payload())
        invalid_tests = tests_payload()
        invalid_tests["testCases"][1]["inputData"] = invalid_tests["testCases"][0]["inputData"]
        client = FakeClient([
            draft_payload(), draft_payload(), plan_payload(), evidence_payload(), validator_payload(),
            primary_payload(), independent_payload(), invalid_tests, tests_payload(), review_payload(),
        ])

        result = ProblemGenerationWorkflow(client, self.settings()).run(request)

        self.assertEqual(len(result["testCases"]), 8)
        self.assertEqual(client.stages.count("test_plan"), 2)
        retry_payloads = [
            payload for payload in client.payloads
            if payload["schemaName"] == "xcpc_test_plan"
        ]
        self.assertEqual(len(retry_payloads), 2)
        self.assertIn("canonicalize", retry_payloads[1]["systemPrompt"])
        self.assertGreaterEqual(result["_meta"]["maxStageCalls"], result["_meta"]["stageCalls"])
        self.assertGreaterEqual(result["_meta"]["maxModelCalls"], result["_meta"]["modelCalls"])


if __name__ == "__main__":
    unittest.main()
