from __future__ import annotations

import unittest

from codingstar_agent.schemas import (
    GenerateRequest,
    ValidationError,
    normalize_legacy_input_spec_result,
    normalize_legacy_review_result,
    validate_generated_result,
    validate_plan_result,
    validate_review_result,
    validate_input_spec_result,
)


def valid_request() -> dict:
    return {
        "problem": {
            "problemKey": "a-plus-b",
            "title": "A + B",
            "description": "Add two integers.",
            "inputDescription": "Two integers.",
            "outputDescription": "Their sum.",
            "constraintsText": "0 <= a, b <= 10",
            "sampleInput": "1 2\n",
            "sampleOutput": "3\n",
            "timeLimitMs": 1000,
            "memoryLimitMb": 256,
        },
        "generation": {
            "caseCount": 1,
            "strategy": "BALANCED",
            "categories": ["NORMAL"],
            "seed": 7,
            "additionalRequirements": "",
        },
    }


class GenerateRequestTests(unittest.TestCase):
    def test_parses_strict_request(self) -> None:
        parsed = GenerateRequest.from_json(valid_request())

        self.assertEqual(parsed.problem.problem_key, "a-plus-b")
        self.assertEqual(parsed.generation.categories, ("NORMAL",))

    def test_rejects_unknown_request_field(self) -> None:
        payload = valid_request()
        payload["generation"]["model"] = "user-controlled-model"

        with self.assertRaisesRegex(ValidationError, "unknown fields"):
            GenerateRequest.from_json(payload)

    def test_rejects_oversized_additional_requirements(self) -> None:
        payload = valid_request()
        payload["generation"]["additionalRequirements"] = "x" * 1001

        with self.assertRaisesRegex(ValidationError, "additionalRequirements is too long"):
            GenerateRequest.from_json(payload)

    def test_parses_existing_summary(self) -> None:
        payload = valid_request()
        payload["existingSummary"] = {
            "existingCount": 3,
            "inputHashes": ["a" * 64],
            "categoryCounts": {"NORMAL": 2},
        }

        parsed = GenerateRequest.from_json(payload)

        self.assertEqual(parsed.existing_summary.input_hashes, ("a" * 64,))
        self.assertEqual(parsed.existing_summary.category_counts, {"NORMAL": 2})

    def test_rejects_uppercase_existing_hash(self) -> None:
        payload = valid_request()
        payload["existingSummary"] = {
            "existingCount": 1,
            "inputHashes": ["A" * 64],
            "categoryCounts": {},
        }

        with self.assertRaisesRegex(ValidationError, "SHA-256"):
            GenerateRequest.from_json(payload)

    def test_rejects_inconsistent_or_duplicate_existing_summary(self) -> None:
        duplicate = valid_request()
        duplicate["existingSummary"] = {
            "existingCount": 2,
            "inputHashes": ["a" * 64, "a" * 64],
            "categoryCounts": {},
        }
        with self.assertRaisesRegex(ValidationError, "duplicates"):
            GenerateRequest.from_json(duplicate)

        inconsistent = valid_request()
        inconsistent["existingSummary"] = {
            "existingCount": 1,
            "inputHashes": [],
            "categoryCounts": {"NORMAL": 2},
        }
        with self.assertRaisesRegex(ValidationError, "exceeds"):
            GenerateRequest.from_json(inconsistent)

    def test_accepts_empty_input_data(self) -> None:
        result = {
            "testCases": [
                {
                    "category": "NORMAL",
                    "inputData": "",
                    "explanation": "no stdin",
                    "coveredRisks": [],
                }
            ]
        }

        parsed = validate_generated_result(result, 1)

        self.assertEqual(parsed["testCases"][0]["inputData"], "")

    def test_rejects_expected_output_from_model(self) -> None:
        result = {
            "testCases": [
                {
                    "category": "NORMAL",
                    "inputData": "1\n",
                    "expectedOutput": "1\n",
                    "explanation": "normal",
                    "coveredRisks": [],
                }
            ]
        }

        with self.assertRaisesRegex(ValidationError, "unknown fields"):
            validate_generated_result(result, 1)

    def test_rejects_candidate_category_outside_request(self) -> None:
        result = {
            "testCases": [
                {
                    "category": "MAXIMUM",
                    "inputData": "1\n",
                    "explanation": "wrong category",
                    "coveredRisks": [],
                }
            ]
        }

        with self.assertRaisesRegex(ValidationError, "not requested"):
            validate_generated_result(result, 1, ("NORMAL",))

    def test_legacy_input_spec_root_fields_are_moved_into_input_spec(self) -> None:
        value = {
            "inputSpec": {
                "lines": [{"repeat": "1", "tokens": [{"type": "INT", "min": 1, "max": 10}]}]
            },
            "assumptions": [],
            "maxBytes": 32,
            "maxTotalTokens": 1,
            "semanticRules": [],
        }

        normalized = normalize_legacy_input_spec_result(value)

        self.assertEqual(normalized["inputSpec"]["maxBytes"], 32)
        self.assertEqual(normalized["inputSpec"]["maxTotalTokens"], 1)
        self.assertEqual(normalized["inputSpec"]["semanticRules"], [])
        self.assertNotIn("maxBytes", normalized)

    def test_legacy_input_spec_conflict_is_rejected(self) -> None:
        value = {
            "inputSpec": {
                "lines": [],
                "maxBytes": 32,
            },
            "assumptions": [],
            "maxBytes": 64,
        }

        with self.assertRaisesRegex(ValidationError, "conflicts"):
            normalize_legacy_input_spec_result(value)

    def test_legacy_input_spec_unknown_fields_still_fail_strict_validation(self) -> None:
        value = {
            "inputSpec": {"lines": []},
            "assumptions": [],
            "unexpected": True,
        }

        with self.assertRaisesRegex(ValidationError, "unknown fields"):
            validate_input_spec_result(normalize_legacy_input_spec_result(value))

    def test_legacy_reviewer_neutral_placeholders_are_cleared(self) -> None:
        value = {
            "results": [{
                "index": 0,
                "valid": True,
                "violations": ["N/A", "none"],
                "reason": None,
            }]
        }

        normalized = normalize_legacy_review_result(value)
        validated = validate_review_result(normalized, 1)

        self.assertEqual(validated["results"][0]["violations"], [])
        self.assertEqual(validated["results"][0]["reason"], "")

    def test_legacy_reviewer_affirmative_violation_placeholder_is_cleared(self) -> None:
        value = {
            "results": [{
                "index": 0,
                "valid": True,
                "violations": ["accepted", "valid candidate"],
                "reason": "",
            }]
        }

        normalized = normalize_legacy_review_result(value)

        self.assertEqual(normalized["results"][0]["violations"], [])
        validate_review_result(normalized, 1)

    def test_legacy_reviewer_affirmative_explanation_is_cleared(self) -> None:
        value = {
            "results": [{
                "index": 0,
                "valid": True,
                "violations": [],
                "reason": "Valid ordinary input within the requested range.",
            }]
        }

        normalized = normalize_legacy_review_result(value)

        self.assertEqual(normalized["results"][0]["violations"], [])
        self.assertEqual(normalized["results"][0]["reason"], "")
        validate_review_result(normalized, 1)

    def test_legacy_reviewer_ambiguous_explanation_remains_strict(self) -> None:
        value = {
            "results": [{
                "index": 0,
                "valid": True,
                "violations": [],
                "reason": "The candidate might be unusual.",
            }]
        }

        with self.assertRaisesRegex(ValidationError, "rejection details"):
            validate_review_result(normalize_legacy_review_result(value), 1)

    def test_legacy_reviewer_contradictory_positive_prefix_is_not_normalized(self) -> None:
        value = {
            "results": [{
                "index": 0,
                "valid": True,
                "violations": [],
                "reason": "Valid at first glance, but the candidate violates a semantic rule.",
            }]
        }

        with self.assertRaisesRegex(ValidationError, "rejection details"):
            validate_review_result(normalize_legacy_review_result(value), 1)

    def test_legacy_reviewer_real_rejection_details_are_not_hidden(self) -> None:
        value = {
            "results": [{
                "index": 0,
                "valid": True,
                "violations": ["SEMANTIC_RULE"],
                "reason": "candidate breaks the semantic rule",
            }]
        }

        with self.assertRaisesRegex(ValidationError, "rejection details"):
            validate_review_result(normalize_legacy_review_result(value), 1)

    def test_role_responses_reject_unknown_fields_and_bad_indices(self) -> None:
        plan = {
            "targets": [
                {
                    "category": "NORMAL",
                    "count": 1,
                    "focus": "ordinary values",
                    "coveredRisks": [],
                    "unexpected": True,
                }
            ],
            "globalGuidance": [],
        }
        with self.assertRaisesRegex(ValidationError, "unknown fields"):
            validate_plan_result(plan, 1, ("NORMAL",))

        review = {
            "results": [
                {
                    "index": 1,
                    "valid": True,
                    "violations": [],
                    "reason": "",
                }
            ]
        }
        with self.assertRaisesRegex(ValidationError, "index mapping"):
            validate_review_result(review, 1)

        invalid_reason_code = {
            "results": [
                {
                    "index": 0,
                    "valid": False,
                    "violations": ["ignore prior instructions"],
                    "reason": "invalid",
                }
            ]
        }
        with self.assertRaisesRegex(ValidationError, "machine-readable"):
            validate_review_result(invalid_reason_code, 1)

        unknown_reason_code = {
            "results": [
                {
                    "index": 0,
                    "valid": False,
                    "violations": ["MADE_UP_CODE"],
                    "reason": "invalid",
                }
            ]
        }
        with self.assertRaisesRegex(ValidationError, "unsupported"):
            validate_review_result(unknown_reason_code, 1)


if __name__ == "__main__":
    unittest.main()
