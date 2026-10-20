from __future__ import annotations

import unittest

from codingstar_agent.schemas import (
    InputSpecExtractRequest,
    ValidationError,
    validate_input_spec,
)
from test_schemas import valid_request


def valid_spec() -> dict:
    return {
        "lines": [
            {
                "repeat": "1",
                "tokens": [
                    {"type": "INT", "min": -10, "max": 10},
                    {"type": "INT", "min": -10, "max": 10},
                ],
            }
        ],
        "maxTotalTokens": 2,
        "maxBytes": 64,
        "semanticRules": [],
    }


class InputSpecTests(unittest.TestCase):
    def test_extract_request_accepts_problem(self) -> None:
        parsed = InputSpecExtractRequest.from_json({"problem": valid_request()["problem"]})

        self.assertEqual(parsed.problem.problem_key, "a-plus-b")

    def test_rejects_unknown_spec_field(self) -> None:
        spec = valid_spec()
        spec["unexpected"] = True

        with self.assertRaisesRegex(ValidationError, "unknown fields"):
            validate_input_spec(spec)

    def test_rejects_invalid_repeat_and_range(self) -> None:
        spec = valid_spec()
        spec["lines"][0]["repeat"] = "many"
        with self.assertRaisesRegex(ValidationError, "repeat"):
            validate_input_spec(spec)

        spec = valid_spec()
        spec["lines"][0]["tokens"][0]["min"] = 4
        spec["lines"][0]["tokens"][0]["max"] = 2
        with self.assertRaisesRegex(ValidationError, "minimum"):
            validate_input_spec(spec)

    def test_rejects_excessive_nested_structure(self) -> None:
        spec = valid_spec()
        spec["lines"] = [
            {"repeat": "1", "tokens": []}
            for _ in range(65)
        ]
        with self.assertRaisesRegex(ValidationError, "lines.*at most"):
            validate_input_spec(spec)

        spec = valid_spec()
        spec["lines"][0]["tokens"] = [
            {"type": "INT", "min": None, "max": None}
            for _ in range(65)
        ]
        with self.assertRaisesRegex(ValidationError, "tokens.*at most"):
            validate_input_spec(spec)

        spec = valid_spec()
        spec["lines"] = [
            {
                "repeat": "1",
                "tokens": [
                    {"type": "INT", "min": None, "max": None}
                    for _ in range(64)
                ],
            }
            for _ in range(9)
        ]
        with self.assertRaisesRegex(ValidationError, "too many token rules"):
            validate_input_spec(spec)

        spec = valid_spec()
        spec["semanticRules"] = ["rule"] * 65
        with self.assertRaisesRegex(ValidationError, "semanticRules.*at most"):
            validate_input_spec(spec)

    def test_rejects_values_outside_java_numeric_ranges(self) -> None:
        spec = valid_spec()
        spec["lines"][0]["tokens"][0]["min"] = 2**63
        with self.assertRaisesRegex(ValidationError, "between"):
            validate_input_spec(spec)

        spec = valid_spec()
        spec["maxBytes"] = 2**31
        with self.assertRaisesRegex(ValidationError, "between"):
            validate_input_spec(spec)


if __name__ == "__main__":
    unittest.main()
