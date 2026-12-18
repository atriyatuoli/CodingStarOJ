from __future__ import annotations

import json
import time
import unittest
from unittest.mock import MagicMock, patch
from dataclasses import replace
from tempfile import TemporaryDirectory
from pathlib import Path
import sqlite3
from contextlib import closing
from threading import BoundedSemaphore
from codingstar_agent.quota import ProviderCapacityError

from codingstar_agent.config import Settings
from codingstar_agent.invocation import Invocation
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


class ParallelCapacityTests(unittest.TestCase):
    def test_busy_branch_releases_local_slot_and_sends_only_once(self):
        slots = BoundedSemaphore(1)
        def wait(seconds):
            self.assertTrue(slots.acquire(blocking=False))
            slots.release()
        client = LlmClient(settings(), sleeper=wait, outbound_slots=slots)
        deadline = time.monotonic() + 5
        invocation = Invocation({"X-AI-Task": "apg_test"}, deadline, model_calls=1)
        budget = InvocationBudget(deadline, 3, 3, invocation=invocation)
        client._quota = MagicMock()
        client._quota.acquire.side_effect = [ProviderCapacityError(), "permit"]
        client._opener = MagicMock()
        response = client._opener.open.return_value.__enter__.return_value
        response.status = 200
        response.headers = None
        response.read.return_value = b"{}"
        self.assertEqual(client._send_once({}, budget).status, 200)
        client._opener.open.assert_called_once()
        self.assertEqual(invocation.model_calls, 2)
        client._quota.finish.assert_called_once_with("permit", True)


class AnswerCaptureTests(unittest.TestCase):
    def test_usage_is_local_to_one_model_attempt_and_redacted(self):
        client = LlmClient(settings())
        client._opener = MagicMock()
        response = client._opener.open.return_value.__enter__.return_value
        response.status = 200
        response.headers = None
        response.read.side_effect = [
            json.dumps({"choices": [{"message": {"content": "{}"}}], "usage": usage}).encode()
            for usage in ({"prompt_tokens": 120, "completion_tokens": 10,
                           "prompt_tokens_details": {"cached_tokens": 100}, "secret": "PRIVATE"}, {})
        ]
        deadline = time.monotonic() + 30
        identity = {"X-AI-Task": "apg_cache", "X-AI-Request": "trace", "X-AI-Attempt": "1"}
        budget = InvocationBudget(deadline, 2, 2, invocation=Invocation(identity, deadline))
        with self.assertLogs("codingstar_agent.requests", level="INFO") as captured:
            for stage in ("validator", "review"):
                client._invoke_stage(stage, lambda _: {"prompt": "PRIVATE"}, dict, budget)
        rows = [json.loads(record.getMessage()) for record in captured.records]
        first, second = [r for r in rows if r["event"] == "agent.model.timing"]
        self.assertEqual((first["stage"], first["promptTokens"], first["completionTokens"],
                          first["cachedTokens"]), ("validator", 120, 10, 100))
        self.assertNotEqual(first["modelRequest"], second["modelRequest"])
        self.assertNotIn("cachedTokens", second)
        self.assertNotIn("PRIVATE", str(rows))

    def test_retains_only_teacher_answers_including_invalid_json(self):
        with TemporaryDirectory() as root:
            client = LlmClient(replace(settings(), problem_answer_log_dir=root))
            deadline = time.monotonic() + 30
            def run(task, content, finish_reason="stop"):
                body = json.dumps({"private_metadata": "provider-only", "choices": [
                    {"finish_reason": finish_reason, "message": {"content": content}}]}).encode()
                identity = {"X-AI-Task": task, "X-AI-Request": "trace", "X-AI-Attempt": "1"}
                budget = InvocationBudget(deadline, 2, 2, invocation=Invocation(identity, deadline))
                with patch.object(client, "_send_once", return_value=_HttpResult(200, body, None)):
                    return client._invoke_stage("test_plan", lambda _: {"prompt": "prompt-only"}, dict, budget)
            with self.assertLogs("codingstar_agent.requests", level="INFO") as captured:
                self.assertEqual(run("apg_capture", "{}"), {})
                with self.assertRaises(LlmError):
                    run("apg_capture", "private-answer test-key", "length")
                run("coach_private", "{}")
            with closing(sqlite3.connect(Path(root) / "problem-answers.sqlite3")) as database:
                rows = database.execute("SELECT outcome,content,model_request FROM answers ORDER BY rowid").fetchall()
            self.assertEqual([row[:2] for row in rows], [("VALIDATED", "{}"), ("SCHEMA_ERROR", "private-answer [REDACTED]")])
            events = [json.loads(record.getMessage()) for record in captured.records]
            validation = next(event for event in events if event["event"] == "agent.model.validation")
            self.assertEqual(validation["modelRequest"], rows[1][2])
            saved = [event for event in events if event["event"] == "agent.answer.saved"]
            self.assertTrue(saved[1]["lengthLimited"])
            self.assertFalse(saved[1]["emptyContent"])
            self.assertNotIn("private-answer", str(events))
            self.assertNotIn("provider-only", str(rows))
            self.assertNotIn("prompt-only", str(rows))
            client = LlmClient(replace(settings(), problem_answer_log_dir=str(Path(root) / "problem-answers.sqlite3")))
            self.assertEqual(run("apg_capture", "{}"), {})


class StageTraceTests(unittest.TestCase):
    def test_provider_error_and_invalid_output_are_distinguishable_by_task(self):
        client = LlmClient(settings())
        identity = {"X-AI-Task": "apg_trace", "X-AI-Attempt": "1",
                    "X-AI-Request": "44f52e84-ac39-4b00-ad37-cab698f527b6"}
        for status, outcome in [(503, "HTTP_5XX"), (200, "HTTP_2XX")]:
            with self.subTest(status=status):
                deadline = time.monotonic() + 30
                budget = InvocationBudget(deadline, 3, 3, invocation=Invocation(identity, deadline))
                with patch.object(client, "_send_once", return_value=_HttpResult(status, b"PRIVATE_BODY", None)) as send:
                    with self.assertLogs("codingstar_agent.requests", level="INFO") as captured:
                        with self.assertRaises(LlmError):
                            client._invoke_stage("draft", lambda structured: {"prompt": "PRIVATE_INPUT"},
                                                 lambda value: value, budget)
                send.assert_called_once()
                events = [json.loads(row.getMessage()) for row in captured.records]
                self.assertEqual(events[0]["event"], "agent.stage.started")
                self.assertEqual(events[-1]["event"], "agent.stage.failed")
                self.assertTrue(all(row["task"] == "apg_trace" and row["stage"] == "draft"
                                    and row["aiRequest"] == identity["X-AI-Request"] for row in events))
                self.assertEqual((events[1]["httpStatus"], events[1]["outcome"]), (status, outcome))
                if status == 200:
                    self.assertEqual(events[2]["outcome"], "SCHEMA_ERROR")
                self.assertNotIn("PRIVATE_", str(events))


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
    def test_reasoning_effort_is_opt_in_and_scoped_to_problem_generation(self):
        def payload(config, name):
            return LlmClient(config)._role_payload("system", {}, name, {}, False, None)

        config = replace(settings(), llm_problem_reasoning_effort="none")
        self.assertEqual(payload(config, "xcpc_validator")["reasoning_effort"], "none")
        self.assertNotIn("reasoning_effort", payload(config, "coach_step"))
        self.assertNotIn("reasoning_effort", payload(settings(), "xcpc_validator"))

    def test_builds_structured_output_payload(self) -> None:
        client = LlmClient(settings())
        payload = client._build_payload(GenerateRequest.from_json(valid_request()), True)

        self.assertEqual(payload["model"], "test-model")
        self.assertIn("response_format", payload)
        self.assertNotIn("expectedOutput", json.dumps(payload))

    def test_non_structured_payload_carries_the_json_schema_contract(self) -> None:
        # Providers without response_format support still need the explicit
        # shape; otherwise the model invents one and every retry fails local
        # validation (for example a flat problem draft envelope).
        client = LlmClient(replace(settings(), llm_structured_output=False))
        payload = client._build_payload(GenerateRequest.from_json(valid_request()), False)

        self.assertNotIn("response_format", payload)
        system = payload["messages"][0]["content"]
        self.assertIn("JSON Schema", system)
        self.assertIn('"testCases"', system)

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
