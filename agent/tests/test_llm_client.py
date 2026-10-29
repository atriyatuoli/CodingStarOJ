from __future__ import annotations

import json
import time
import unittest
from unittest.mock import patch

from codingstar_agent.config import Settings
from codingstar_agent.llm_client import (
    InvocationBudget,
    LlmClient,
    LlmError,
    LlmTimeoutError,
    _HttpResult,
)
from codingstar_agent.schemas import GenerateRequest, InputSpecExtractRequest
from test_schemas import valid_request


def settings() -> Settings:
    return Settings(
        host="127.0.0.1",
        port=8001,
        agent_api_token="",
        llm_base_url="http://example.test/v1",
        llm_api_key="test-key",
        llm_model="test-model",
        llm_timeout_seconds=1,
        llm_max_response_bytes=1024,
        llm_structured_output=True,
    )


class CheckHealthBudgetTests(unittest.TestCase):
    """A readiness probe must survive one provider hiccup.

    Regression guard: ``InvocationBudget.reserve_model_call`` hands a single
    attempt ``min(per_call_timeout, remaining)``. When the per-attempt cap was
    not smaller than the total envelope, the first attempt consumed everything,
    ``can_call_model()`` went false, and the configured transport retry never
    ran — so one provider that accepted the request and stayed silent produced
    a hard 504 instead of being absorbed by exactly one retry.
    """

    class _SilentThenOkOpener:
        """Times out on the first attempt, succeeds on the second."""

        def __init__(self) -> None:
            self.timeouts: list[float] = []
            self.calls = 0

        def open(self, http_request, timeout):
            self.timeouts.append(timeout)
            self.calls += 1
            if self.calls == 1:
                raise TimeoutError("read operation timed out")

            class Response:
                status = 200
                headers = None

                def __enter__(self):
                    return self

                def __exit__(self, exc_type, exc, traceback):
                    return False

                def read(self, limit):
                    return b'{"choices":[{"message":{"content":"OK"}}]}'

            return Response()

    def _health_settings(self, **overrides) -> Settings:
        base = dict(
            host="127.0.0.1",
            port=8001,
            agent_api_token="",
            llm_base_url="http://example.test/v1",
            llm_api_key="test-key",
            llm_model="test-model",
            llm_timeout_seconds=60,
            llm_max_response_bytes=1024,
            llm_structured_output=True,
            llm_health_timeout_seconds=30,
            llm_max_transport_retries=2,
        )
        base.update(overrides)
        return Settings(**base)

    def test_health_retries_after_one_silent_provider_response(self) -> None:
        client = LlmClient(self._health_settings())
        opener = self._SilentThenOkOpener()
        client._opener = opener
        client._sleep_with_deadline = lambda delay, budget: None  # no real backoff

        self.assertTrue(client.check_health())
        self.assertEqual(opener.calls, 2, "the configured retry must actually run")

    def test_per_attempt_cap_leaves_room_for_the_retry(self) -> None:
        client = LlmClient(self._health_settings())
        opener = self._SilentThenOkOpener()
        client._opener = opener
        client._sleep_with_deadline = lambda delay, budget: None

        client.check_health()

        # Envelope 30s, 3 attempts -> 30*0.75/3 = 7.5s per attempt. The point is
        # not the exact number but that it is strictly below the envelope, which
        # is what makes the retry reachable.
        self.assertEqual(len(opener.timeouts), 2)
        for timeout in opener.timeouts:
            self.assertLess(timeout, 30.0)
            self.assertGreaterEqual(timeout, 1.0)

    def test_health_probe_gives_up_within_its_envelope(self) -> None:
        """A provider that never answers must fail, not hang past the envelope."""

        class AlwaysSilent:
            def __init__(self) -> None:
                self.calls = 0

            def open(self, http_request, timeout):
                self.calls += 1
                raise TimeoutError("read operation timed out")

        client = LlmClient(self._health_settings())
        opener = AlwaysSilent()
        client._opener = opener
        client._sleep_with_deadline = lambda delay, budget: None

        start = time.monotonic()
        with self.assertRaises(LlmTimeoutError):
            client.check_health()
        # Bounded by the envelope, not by an unbounded retry loop.
        self.assertLess(time.monotonic() - start, 30.0)
        # 1 primary + 2 retries, then stop.
        self.assertEqual(opener.calls, 3)


class LlmClientTests(unittest.TestCase):
    def test_builds_structured_output_payload(self) -> None:
        client = LlmClient(settings())
        payload = client._build_payload(GenerateRequest.from_json(valid_request()), True)

        self.assertEqual(payload["model"], "test-model")
        self.assertIn("response_format", payload)
        self.assertNotIn("expectedOutput", json.dumps(payload))

    def test_uses_stable_service_user_agent_for_provider_compatibility(self) -> None:
        client = LlmClient(settings())

        headers = client._request_headers(client._endpoint())

        self.assertEqual(headers["User-Agent"], "CodingStarOJ-Agent/1.0")
        self.assertEqual(headers["Accept"], "application/json")
        self.assertNotIn("Python-urllib", headers["User-Agent"])

    def test_problem_stage_timeout_override_does_not_change_legacy_default(self) -> None:
        class Response:
            status = 200
            headers = None

            def __enter__(self):
                return self

            def __exit__(self, exc_type, exc, traceback):
                return False

            def read(self, limit):
                return b'{"choices":[{"message":{"content":"{}"}}]}'

        class Opener:
            def __init__(self) -> None:
                self.timeouts: list[float] = []

            def open(self, http_request, timeout):
                self.timeouts.append(timeout)
                return Response()

        client = LlmClient(settings())
        opener = Opener()
        client._opener = opener

        client._send_once(
            {"model": "test-model"},
            InvocationBudget(time.monotonic() + 60, 0, 2),
            request_timeout_seconds=17,
        )
        client._send_once(
            {"model": "test-model"},
            InvocationBudget(time.monotonic() + 60, 0, 2),
        )

        self.assertEqual(opener.timeouts, [17, 1])

    def test_prompt_allows_empty_input_for_no_stdin_problems(self) -> None:
        self.assertIn("empty string", LlmClient._system_prompt())
    def test_input_spec_prompt_requires_nested_limits_and_rules(self) -> None:
        prompt = LlmClient._input_spec_system_prompt()

        self.assertIn("inside the inputSpec object", prompt)
        self.assertIn("never beside inputSpec", prompt)
        self.assertIn("semanticRules", prompt)

    def test_parses_strict_chat_completion(self) -> None:
        client = LlmClient(settings())
        body = json.dumps(
            {
                "choices": [
                    {
                        "message": {
                            "content": json.dumps(
                                {
                                    "testCases": [
                                        {
                                            "category": "BOUNDARY",
                                            "inputData": "1 2\n",
                                            "explanation": "boundary",
                                            "coveredRisks": ["lower-bound"],
                                        }
                                    ]
                                }
                            )
                        }
                    }
                ]
            }
        ).encode()

        result = client._parse_response(body, 1)

        self.assertEqual(result["testCases"][0]["inputData"], "1 2\n")

    def test_parses_legacy_input_spec_fields_at_the_response_root(self) -> None:
        client = LlmClient(settings())
        body = json.dumps(
            {
                "choices": [
                    {
                        "message": {
                            "content": json.dumps(
                                {
                                    "assumptions": [],
                                    "inputSpec": {
                                        "lines": [
                                            {
                                                "repeat": "1",
                                                "tokens": [{"type": "INT", "min": 1, "max": 10}],
                                            }
                                        ]
                                    },
                                    "maxBytes": None,
                                    "maxTotalTokens": None,
                                    "semanticRules": [],
                                }
                            )
                        }
                    }
                ]
            }
        ).encode()

        result = client._parse_input_spec_response(body)

        self.assertIsNone(result["inputSpec"]["maxBytes"])
        self.assertIsNone(result["inputSpec"]["maxTotalTokens"])
        self.assertEqual(result["inputSpec"]["semanticRules"], [])

    def test_extract_input_spec_normalizes_legacy_provider_shape_through_stage_call(self) -> None:
        client = LlmClient(settings(), sleeper=lambda _: None)
        response = {
            "assumptions": [],
            "inputSpec": {
                "lines": [
                    {
                        "repeat": "1",
                        "tokens": [{"type": "INT", "min": 1, "max": 10}],
                    }
                ]
            },
            "maxBytes": 32,
            "maxTotalTokens": 1,
            "semanticRules": [],
        }
        body = self._chat_completion(response)

        def send_once(payload, budget):
            budget.reserve_model_call(1)
            return _HttpResult(200, body, None)

        with patch.object(client, "_send_once", side_effect=send_once):
            result = client.extract_input_spec(
                InputSpecExtractRequest.from_json({"problem": valid_request()["problem"]})
            )

        self.assertEqual(result["inputSpec"]["maxBytes"], 32)
        self.assertEqual(result["inputSpec"]["maxTotalTokens"], 1)
        self.assertEqual(result["inputSpec"]["semanticRules"], [])
        self.assertEqual(result["_meta"]["prompt"], "input-spec-v2: structured problem data")

    def test_review_stage_normalizes_legacy_neutral_details_through_real_call_path(self) -> None:
        client = LlmClient(settings(), sleeper=lambda _: None)
        response = {
            "results": [
                {
                    "index": 0,
                    "valid": True,
                    "violations": ["N/A", "none"],
                    "reason": None,
                }
            ]
        }
        body = self._chat_completion(response)
        value = GenerateRequest.from_json(valid_request())
        plan = {
            "targets": [{
                "category": "NORMAL",
                "count": 1,
                "focus": "ordinary values",
                "coveredRisks": [],
            }],
            "globalGuidance": [],
        }

        def send_once(payload, budget):
            budget.reserve_model_call(1)
            return _HttpResult(200, body, None)

        with patch.object(client, "_send_once", side_effect=send_once):
            result = client.review_candidates(
                value,
                [{"category": "NORMAL", "inputData": "1 2\n"}],
                plan,
                InvocationBudget(time.monotonic() + 10, 1, 2),
            )

        self.assertEqual(result["results"], [{
            "index": 0,
            "valid": True,
            "violations": [],
            "reason": "",
        }])

    def test_review_stage_clears_affirmative_explanation_through_real_call_path(self) -> None:
        client = LlmClient(settings(), sleeper=lambda _: None)
        response = {
            "results": [{
                "index": 0,
                "valid": True,
                "violations": [],
                "reason": "Valid ordinary in-range pair with appropriate NORMAL coverage.",
            }]
        }
        body = self._chat_completion(response)
        value = GenerateRequest.from_json(valid_request())
        plan = {
            "targets": [{
                "category": "NORMAL",
                "count": 1,
                "focus": "ordinary values",
                "coveredRisks": [],
            }],
            "globalGuidance": [],
        }

        def send_once(payload, budget):
            budget.reserve_model_call(1)
            return _HttpResult(200, body, None)

        with patch.object(client, "_send_once", side_effect=send_once):
            result = client.review_candidates(
                value,
                [{"category": "NORMAL", "inputData": "1 2\n"}],
                plan,
                InvocationBudget(time.monotonic() + 10, 1, 2),
            )

        self.assertEqual(result["results"][0]["reason"], "")

    def test_review_stage_keeps_real_rejection_details_strict(self) -> None:
        client = LlmClient(settings(), sleeper=lambda _: None)
        response = {
            "results": [{
                "index": 0,
                "valid": True,
                "violations": ["SEMANTIC_RULE"],
                "reason": "candidate breaks the semantic rule",
            }]
        }
        body = self._chat_completion(response)
        value = GenerateRequest.from_json(valid_request())
        plan = {
            "targets": [{
                "category": "NORMAL",
                "count": 1,
                "focus": "ordinary values",
                "coveredRisks": [],
            }],
            "globalGuidance": [],
        }

        def send_once(payload, budget):
            budget.reserve_model_call(1)
            return _HttpResult(200, body, None)

        with patch.object(client, "_send_once", side_effect=send_once):
            with self.assertRaisesRegex(LlmError, "rejection details"):
                client.review_candidates(
                    value,
                    [{"category": "NORMAL", "inputData": "1 2\n"}],
                    plan,
                    InvocationBudget(time.monotonic() + 10, 1, 2),
                )

    def test_input_spec_server_failure_does_not_replay_the_model_request(self) -> None:
        client = LlmClient(settings(), sleeper=lambda _: None)
        responses = [
            _HttpResult(502, b'{"error":"temporary upstream failure"}', None),
            _HttpResult(503, b'{"error":"upstream unavailable"}', None),
        ]
        calls = []

        def send_once(payload, budget):
            budget.reserve_model_call(1)
            calls.append(payload)
            return responses.pop(0)

        with patch.object(client, "_send_once", side_effect=send_once):
            with self.assertRaisesRegex(LlmError, "uncertain server error"):
                client.extract_input_spec(
                    InputSpecExtractRequest.from_json({"problem": valid_request()["problem"]})
                )

        self.assertEqual(len(calls), 1)

    @staticmethod
    def _chat_completion(content: dict) -> bytes:
        return json.dumps({
            "choices": [{"message": {"content": json.dumps(content)}}]
        }).encode()

    def test_rejects_markdown_wrapped_json(self) -> None:
        client = LlmClient(settings())
        body = json.dumps(
            {"choices": [{"message": {"content": "```json\n{}\n```"}}]}
        ).encode()

        with self.assertRaisesRegex(LlmError, "invalid JSON"):
            client._parse_response(body, 1)


if __name__ == "__main__":
    unittest.main()
