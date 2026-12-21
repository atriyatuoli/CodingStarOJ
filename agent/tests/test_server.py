from __future__ import annotations

import json
import logging
import os
from threading import Event, Thread
import unittest
from urllib import error, request

from codingstar_agent.config import Settings
from codingstar_agent.server import AgentServer
from test_input_spec import valid_spec
from test_llm_client import settings
from test_schemas import valid_request


class AgentServerTests(unittest.TestCase):
    def test_operator_can_read_safe_request_counts_and_timings_without_running_a_model_probe(self):
        origin = f'http://127.0.0.1:{self.server.server_port}'
        with self.assertRaises(error.HTTPError) as denied:
            request.urlopen(origin + '/v1/runtime', timeout=2)
        self.assertEqual(denied.exception.code, 401)
        # The handler emits the summary after writing the response body.
        recorded = Event()
        class RequestObserver(logging.Handler):
            def emit(self, record):
                if json.loads(record.getMessage()).get("route") == "/v1/test-cases/generate":
                    recorded.set()

        with self.assertLogs('codingstar_agent.requests', level='INFO') as captured:
            logging.getLogger('codingstar_agent.requests').addHandler(RequestObserver())
            self._post(valid_request(), 'agent-secret')
            self.assertTrue(recorded.wait(2))
        secured = request.Request(origin + '/v1/runtime', headers={'X-Agent-Token': 'agent-secret'})
        with request.urlopen(secured, timeout=2) as response:
            snapshot = json.load(response)
        self.assertEqual(snapshot['pid'], os.getpid())
        self.assertEqual(snapshot['registration'], 'DISABLED')
        generated = next(value for value in snapshot['requests'] if value['route'] == '/v1/test-cases/generate')
        self.assertEqual(generated['count'], 1)
        self.assertEqual(generated['status'], 200)
        self.assertGreaterEqual(generated['durationMs'], 0)
        self.assertNotIn('agent-secret', json.dumps(snapshot))
        self.assertNotIn('5 8', '\n'.join(captured.output))

    def setUp(self) -> None:
        base = settings()
        secured_settings = Settings(
            host=base.host,
            port=0,
            agent_api_token="agent-secret",
            llm_base_url=base.llm_base_url,
            llm_api_key=base.llm_api_key,
            llm_model=base.llm_model,
            llm_timeout_seconds=base.llm_timeout_seconds,
            llm_max_response_bytes=base.llm_max_response_bytes,
            llm_structured_output=base.llm_structured_output,
        )
        self.server = AgentServer(
            ("127.0.0.1", 0),
            secured_settings,
            generate=lambda _: {
                "testCases": [
                    {
                        "category": "NORMAL",
                        "inputData": "5 8\n",
                        "explanation": "ordinary values",
                        "coveredRisks": ["normal-case"],
                    }
                ]
            },
            extract=lambda _: {
                "inputSpec": valid_spec(),
                "assumptions": [],
            },
            generate_problem=lambda _: {"_meta": {"candidateOnly": True}},
            repair_problem=lambda _: {"_meta": {"status": "CANDIDATE_REPAIRED"}},
            check_ai=lambda: True,
        )
        self.thread = Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self) -> None:
        self.server.shutdown()
        self.server.server_close()
        self.thread.join()

    def test_generate_endpoint(self) -> None:
        response = self._post(valid_request(), token="agent-secret")

        self.assertEqual(response["testCases"][0]["inputData"], "5 8\n")

    def test_readiness_is_cheap_and_draining_rejects_new_work(self) -> None:
        def paid_probe() -> bool:
            self.fail("liveness/readiness must never call the model")

        self.server.check_ai = paid_probe
        origin = f"http://127.0.0.1:{self.server.server_port}"
        with request.urlopen(origin + "/ready", timeout=2) as response:
            self.assertEqual(json.load(response), {"status": "ok", "ready": True})

        self.server.begin_draining()

        with self.assertRaises(error.HTTPError) as raised:
            request.urlopen(origin + "/ready", timeout=2)
        self.assertEqual(raised.exception.code, 503)
        with self.assertRaises(error.HTTPError) as raised:
            self._post(valid_request(), token="agent-secret")
        self.assertEqual(raised.exception.code, 503)
        with request.urlopen(origin + "/health", timeout=2) as response:
            self.assertEqual(json.load(response), {"status": "ok"})

    def test_draining_finishes_an_accepted_request_and_has_a_bounded_wait(self) -> None:
        entered, release, completed = Event(), Event(), Event()

        def slow_generation(_):
            entered.set()
            release.wait(2)
            return {"testCases": []}

        self.server.generate = slow_generation
        pending = Thread(target=lambda: (self._post(valid_request(), "agent-secret"), completed.set()))
        pending.start()
        try:
            self.assertTrue(entered.wait(1))
            self.server.begin_draining()
            self.assertFalse(self.server.wait_for_requests(0.01))
            with self.assertRaises(error.HTTPError) as raised:
                self._post(valid_request(), "agent-secret")
            self.assertEqual(raised.exception.code, 503)
            release.set()
            self.assertTrue(self.server.wait_for_requests(1))
            self.assertTrue(completed.wait(1))
        finally:
            release.set()
            pending.join(2)

    def test_health_endpoint_reports_process_liveness_without_requiring_agent_token(self) -> None:
        http_request = request.Request(
            f"http://127.0.0.1:{self.server.server_port}/health",
            method="GET",
        )
        with request.urlopen(http_request, timeout=2) as response:
            payload = json.loads(response.read())

        self.assertEqual(payload["status"], "ok")
        self.assertEqual(payload, {"status": "ok"})

    def test_ai_health_endpoint_requires_token_and_reports_model_availability(self) -> None:
        unauthorized = request.Request(
            f"http://127.0.0.1:{self.server.server_port}/v1/ai/health",
            method="GET",
        )
        with self.assertRaises(error.HTTPError) as raised:
            request.urlopen(unauthorized, timeout=2)
        self.assertEqual(raised.exception.code, 401)

        authorized = request.Request(
            f"http://127.0.0.1:{self.server.server_port}/v1/ai/health",
            method="GET",
            headers={"X-Agent-Token": "agent-secret"},
        )
        with request.urlopen(authorized, timeout=2) as response:
            payload = json.loads(response.read())
        self.assertEqual(payload, {"status": "ok", "ready": True})

    def test_real_model_probe_is_rate_limited_but_cheap_probes_remain_available(self) -> None:
        calls = []
        self.server.check_ai = lambda: calls.append('model') or True
        origin = f'http://127.0.0.1:{self.server.server_port}'
        paid = request.Request(origin + '/v1/ai/health', headers={'X-Agent-Token': 'agent-secret'})
        with request.urlopen(paid, timeout=2) as response:
            self.assertTrue(json.load(response)['ready'])
        with self.assertRaises(error.HTTPError) as limited:
            request.urlopen(paid, timeout=2)
        self.assertEqual(limited.exception.code, 429)
        self.assertGreater(int(limited.exception.headers['Retry-After']), 0)
        limited.exception.close()
        for path in ('/health', '/ready'):
            with request.urlopen(origin + path, timeout=2) as response:
                self.assertEqual(response.status, 200)
        self.assertEqual(calls, ['model'])

    def test_rejected_post_delivers_json_even_while_body_is_in_flight(self):
        from http.client import HTTPConnection

        for path in ("/v1/test-cases/generate", "/v1/coach/step"):
            for body in (None, b"x" * 32768):
                with self.subTest(path=path, sending=body is not None):
                    client = HTTPConnection("127.0.0.1", self.server.server_port, timeout=1)
                    try:
                        # A client may wait for a response or already be uploading.
                        client.request("POST", path, body, {"Content-Length": "32768"})
                        with client.getresponse() as response:
                            self.assertEqual(response.status, 401)
                            self.assertEqual(json.load(response), {"error": "unauthorized"})
                            self.assertEqual(response.getheader("Connection"), "close")
                    finally:
                        client.close()

    def test_requires_agent_token(self) -> None:
        with self.assertRaises(error.HTTPError) as raised:
            self._post(valid_request(), token="")

        self.assertEqual(raised.exception.code, 401)

    def test_input_spec_endpoint(self) -> None:
        response = self._post(
            {"problem": valid_request()["problem"]},
            token="agent-secret",
            path="/v1/input-spec/extract",
        )

        self.assertEqual(response["inputSpec"]["lines"][0]["repeat"], "1")

    def test_problem_generation_endpoint_is_available_without_changing_legacy_routes(self) -> None:
        response = self._post(
            {
                "request": {
                    "topicHint": "a simple graph invariant",
                    "difficulty": "EASY",
                    "targetLanguages": ["CPP17"],
                    "testCaseCount": 8,
                    "additionalRequirements": "",
                    "seed": 1,
                }
            },
            token="agent-secret",
            path="/v1/problems/generate",
        )

        self.assertTrue(response["_meta"]["candidateOnly"])

    def test_problem_repair_endpoint_is_separate_from_legacy_routes(self) -> None:
        response = self._post(
            {
                "request": {
                    "topicHint": "a simple graph invariant",
                    "difficulty": "EASY",
                    "targetLanguages": ["CPP17"],
                    "testCaseCount": 8,
                    "additionalRequirements": "",
                    "seed": 1,
                },
                "package": {
                    "problem": {},
                    "inputSpec": {},
                    "solutionPlan": {},
                    "correctnessEvidence": [],
                    "validator": {},
                    "solutions": [],
                    "testCases": [],
                },
                "feedback": {
                    "issues": ["sample mismatch"],
                    "repairGuidance": "repair the public samples",
                    "repairTargets": ["DRAFT"],
                },
            },
            token="agent-secret",
            path="/v1/problems/repair",
        )

        self.assertEqual(response["_meta"]["status"], "CANDIDATE_REPAIRED")

    def _post(self, payload: dict, token: str, path: str = "/v1/test-cases/generate") -> dict:
        http_request = request.Request(
            f"http://127.0.0.1:{self.server.server_port}{path}",
            data=json.dumps(payload).encode(),
            method="POST",
            headers={
                "Content-Type": "application/json",
                "X-Agent-Token": token,
            },
        )
        with request.urlopen(http_request, timeout=2) as response:
            return json.loads(response.read())


if __name__ == "__main__":
    unittest.main()
