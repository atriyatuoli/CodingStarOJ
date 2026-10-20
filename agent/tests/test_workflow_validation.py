from __future__ import annotations

import unittest

from codingstar_agent.schemas import GenerateRequest
from codingstar_agent.workflow import (
    GenerationWorkflow,
    _validate_input,
    canonical_input_hash,
    canonicalize_for_duplicate_check,
)


def token(token_type: str, minimum: int | None = None, maximum: int | None = None) -> dict:
    return {"type": token_type, "min": minimum, "max": maximum}


def line(repeat: str, *tokens: dict) -> dict:
    return {"repeat": repeat, "tokens": list(tokens)}


def input_spec(
    *lines: dict,
    max_total_tokens: int | None = None,
    max_bytes: int | None = None,
) -> dict:
    return {
        "lines": list(lines),
        "maxTotalTokens": max_total_tokens,
        "maxBytes": max_bytes,
        "semanticRules": [],
    }


def request_for(spec: dict | None, *, sample_input: str = "") -> GenerateRequest:
    return GenerateRequest.from_json(
        {
            "problem": {
                "problemKey": "validation-fixture",
                "title": "Validation fixture",
                "description": "",
                "inputDescription": "",
                "outputDescription": "",
                "constraintsText": "",
                "sampleInput": sample_input,
                "sampleOutput": "",
                "timeLimitMs": 1000,
                "memoryLimitMb": 256,
            },
            "generation": {
                "caseCount": 1,
                "strategy": "BALANCED",
                "categories": ["NORMAL"],
                "seed": 1,
                "additionalRequirements": "",
                "inputSpec": spec,
            },
        }
    )


class CanonicalInputTests(unittest.TestCase):
    def test_matches_java_canonicalization_and_sha256_vectors(self) -> None:
        vectors = (
            (
                "crlf-and-trailing-space",
                "1\r\n2 \r\n",
                "1\n2\n",
                "a6e2b7a040683432de03a18fd8a1939a2fdf82585b364bfc874bdd4095c4cae1",
            ),
            (
                "internal-double-space",
                "1  2\r\n",
                "1  2\n",
                "bf941b7e76c17d799b1cf5f796e8609d24386cfff980d61e03cd030a3fdeb61b",
            ),
            (
                "empty-input",
                "",
                "\n",
                "01ba4719c80b6fe911b091a7c05124b64eeece964e09c058ef8f9805daca546b",
            ),
            (
                "nbsp-is-not-java-whitespace",
                "x\u00a0",
                "x\u00a0\n",
                "15fb0cf33d5e4568a86a387e477dc0e7c5f92a84501a383a613c704dffaeb766",
            ),
        )

        for name, raw, canonical, expected_hash in vectors:
            with self.subTest(name=name):
                self.assertEqual(canonicalize_for_duplicate_check(raw), canonical)
                self.assertEqual(canonical_input_hash(raw), expected_hash)


class StructuralValidationTests(unittest.TestCase):
    def test_no_stdin_problem_accepts_only_the_empty_string(self) -> None:
        value = request_for(input_spec())

        self.assertEqual(_validate_input("", value), [])
        for non_empty in ("\n", "\r", "\r\n", " ", "0", "payload\n"):
            with self.subTest(input=repr(non_empty)):
                self.assertEqual(_validate_input(non_empty, value), ["NO_STDIN"])

    def test_pure_zero_or_more_rule_accepts_empty_input(self) -> None:
        value = request_for(input_spec(line("*", token("INT"))))

        self.assertEqual(_validate_input("", value), [])

    def test_zero_or_more_rule_keeps_non_empty_whitespace_as_a_line(self) -> None:
        value = request_for(input_spec(line("*", token("INT"))))

        self.assertEqual(_validate_input(" ", value), ["TOKEN_COUNT"])

    def test_empty_sample_does_not_add_the_empty_hash(self) -> None:
        value = request_for(input_spec())

        self.assertNotIn(canonical_input_hash(""), GenerationWorkflow._initial_hashes(value))

    def test_global_candidate_byte_limit_applies_without_spec_limit(self) -> None:
        value = request_for(input_spec(line("1", token("STRING"))))

        self.assertEqual(
            _validate_input("12345\n", value, max_candidate_input_bytes=4),
            ["MAX_BYTES"],
        )

    def test_global_candidate_byte_limit_applies_without_input_spec(self) -> None:
        value = request_for(None)

        self.assertEqual(
            _validate_input("12345", value, max_candidate_input_bytes=4),
            ["MAX_BYTES"],
        )

    def test_required_and_one_or_more_rules_reject_empty_input(self) -> None:
        for repeat in ("1", "n"):
            with self.subTest(repeat=repeat):
                value = request_for(input_spec(line(repeat, token("INT"))))
                self.assertEqual(_validate_input("", value), ["EMPTY_INPUT"])

    def test_whitespace_only_input_is_structural_error_not_empty_input(self) -> None:
        value = request_for(input_spec(line("1", token("INT"))))

        self.assertEqual(_validate_input(" ", value), ["TOKEN_COUNT"])

    def test_empty_line_spec_rejects_non_empty_input(self) -> None:
        value = request_for(input_spec(), sample_input="legacy sample\n")

        self.assertIn("LINE_COUNT", _validate_input("payload\n", value))

    def test_adjacent_star_n_and_required_rules_use_a_valid_non_greedy_partition(self) -> None:
        value = request_for(
            input_spec(
                line("*", token("LONG")),
                line("n", token("STRING", 1)),
                line("1", token("STRING", 1)),
            )
        )

        self.assertEqual(_validate_input("alpha\nbeta\nomega\n", value), [])


class TokenValidationTests(unittest.TestCase):
    def test_float_upper_bound_uses_decimal_precision(self) -> None:
        value = request_for(input_spec(line("1", token("FLOAT", -1, 1))))

        self.assertEqual(_validate_input("1.0000000000000000001\n", value), ["TOKEN_VALUE"])
        self.assertEqual(_validate_input("1.0000000000000000000\n", value), [])

    def test_float_suffixes_are_rejected_like_java_big_decimal(self) -> None:
        value = request_for(input_spec(line("1", token("FLOAT"))))

        for suffix in ("f", "F", "d", "D"):
            with self.subTest(suffix=suffix):
                self.assertEqual(_validate_input(f"1{suffix}\n", value), ["TOKEN_VALUE"])

    def test_rejects_text_that_cannot_be_encoded_as_utf8(self) -> None:
        value = request_for(input_spec(line("1", token("STRING"))))

        self.assertEqual(_validate_input("\ud800\n", value), ["INVALID_UTF8"])

    def test_utf8_byte_limit_counts_encoded_bytes(self) -> None:
        exact = request_for(
            input_spec(
                line("1", token("STRING", 1, 1)),
                max_total_tokens=1,
                max_bytes=3,
            )
        )
        too_small = request_for(
            input_spec(
                line("1", token("STRING", 1, 1)),
                max_total_tokens=1,
                max_bytes=2,
            )
        )

        self.assertEqual(_validate_input("\u00e9\n", exact), [])
        self.assertEqual(_validate_input("\u00e9\n", too_small), ["MAX_BYTES"])

    def test_total_token_limit_accepts_boundary_and_rejects_overflow(self) -> None:
        value = request_for(
            input_spec(
                line("*", token("STRING", 1)),
                max_total_tokens=2,
            )
        )

        self.assertEqual(_validate_input("a\nb\n", value), [])
        self.assertEqual(_validate_input("a\nb\nc\n", value), ["MAX_TOTAL_TOKENS"])


if __name__ == "__main__":
    unittest.main()
