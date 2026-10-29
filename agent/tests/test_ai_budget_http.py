from __future__ import annotations

from dataclasses import replace
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Event, Thread
import time
import unittest
from urllib import error, request

from codingstar_agent.server import AgentServer
from codingstar_agent.llm_client import LlmClient
from test_llm_client import settings
from test_schemas import valid_request


class AiBudgetHttpTests(unittest.TestCase):
    """Observe the Java↔Agent contract over real HTTP, without a paid provider."""

    def setUp(self) -> None:
        self.calls = 0

        def generate(_):
            self.calls += 1
            return {"testCases": []}

        self.server = AgentServer(("127.0.0.1", 0), replace(settings(), agent_api_token='fixture'), generate=generate)
        self.thread = Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self) -> None:
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(2)

    def post(self, deadline_ms: int, route='/v1/test-cases/generate', payload=None, **overrides):
        headers = {'X-Agent-Token': 'fixture', 'Content-Type': 'application/json',
                   'X-AI-Protocol': '1', 'X-AI-Task': 'tcg_fixture', 'X-AI-Attempt': '1',
                   'X-AI-Request': 'b9d36c85-112e-4873-9022-e5e2c7ba5a73',
                   'X-AI-Deadline-Ms': str(deadline_ms)}
        headers.update(overrides)
        return request.build_opener(request.ProxyHandler({})).open(request.Request(f'http://127.0.0.1:{self.server.server_port}{route}',
            data=json.dumps(valid_request() if payload is None else payload).encode(), headers=headers, method='POST'), timeout=4)

    def test_an_expired_business_deadline_is_rejected_before_any_workflow_starts(self) -> None:
        with self.assertRaises(error.HTTPError) as raised:
            self.post(int(time.time() * 1000) - 1000)
        self.assertEqual(raised.exception.code, 408)
        self.assertEqual(self.calls, 0)
        self.assertEqual(raised.exception.headers['X-AI-Request'], 'b9d36c85-112e-4873-9022-e5e2c7ba5a73')

    def test_success_echoes_the_business_attempt_separately_from_model_audit(self) -> None:
        with self.post(int(time.time() * 1000) + 1000) as response:
            self.assertEqual(response.status, 200)
            self.assertEqual(response.headers['X-AI-Task'], 'tcg_fixture')
            self.assertEqual(response.headers['X-AI-Attempt'], '1')
            self.assertEqual(response.headers['X-AI-Request'], 'b9d36c85-112e-4873-9022-e5e2c7ba5a73')
            self.assertEqual(json.load(response), {'testCases': []})

    def test_a_partial_or_invalid_context_is_rejected_without_calling_a_workflow(self) -> None:
        for value in ('0', '-1', 'model-attempt', '1\u00e9'):
            with self.subTest(attempt=value), self.assertRaises(error.HTTPError) as raised:
                self.post(int(time.time() * 1000) + 1000, **{'X-AI-Attempt': value})
            self.assertEqual(raised.exception.code, 400)
        self.assertEqual(self.calls, 0)

    def test_a_silent_model_body_uses_the_remaining_business_time_and_is_not_replayed(self) -> None:
        release, entered = Event(), Event()
        calls = []

        class Provider(BaseHTTPRequestHandler):
            def do_POST(self):
                self.rfile.read(int(self.headers['Content-Length']))
                calls.append(1)
                self.send_response(200)
                self.send_header('Content-Length', '100')
                self.end_headers()
                entered.set()
                release.wait(5)
                self.close_connection = True

            def log_message(self, *args):
                pass

        provider = ThreadingHTTPServer(('127.0.0.1', 0), Provider)
        worker = Thread(target=provider.serve_forever, daemon=True)
        worker.start()
        self.server.extract = LlmClient(replace(settings(), llm_base_url=f'http://127.0.0.1:{provider.server_port}/v1',
            llm_timeout_seconds=3)).extract_input_spec
        try:
            started = time.monotonic()
            with self.assertRaises(error.HTTPError) as raised:
                self.post(int(time.time() * 1000) + 200, route='/v1/input-spec/extract', payload={'problem': valid_request()['problem']})
            self.assertTrue(entered.is_set())
            self.assertEqual(raised.exception.code, 504)
            self.assertLess(time.monotonic() - started, 1)
            self.assertEqual(len(calls), 1)
        finally:
            release.set()
            provider.shutdown()
            provider.server_close()
            worker.join(2)

    def test_model_server_errors_and_disconnects_are_not_replayed(self) -> None:
        for mode in ('server-error', 'disconnect'):
            with self.subTest(mode=mode):
                calls = []

                class Provider(BaseHTTPRequestHandler):
                    def do_POST(self):
                        self.rfile.read(int(self.headers['Content-Length']))
                        calls.append(1)
                        if mode == 'server-error':
                            self.send_response(503)
                            self.send_header('Content-Length', '0')
                            self.end_headers()
                        self.close_connection = True

                    def log_message(self, *args):
                        pass

                provider = ThreadingHTTPServer(('127.0.0.1', 0), Provider)
                worker = Thread(target=provider.serve_forever, daemon=True)
                worker.start()
                self.server.extract = LlmClient(replace(settings(),
                    llm_base_url=f'http://127.0.0.1:{provider.server_port}/v1')).extract_input_spec
                try:
                    with self.assertRaises(error.HTTPError) as raised:
                        self.post(int(time.time() * 1000) + 2000, route='/v1/input-spec/extract',
                            payload={'problem': valid_request()['problem']})
                    self.assertEqual(raised.exception.code, 502)
                    self.assertEqual(len(calls), 1)
                finally:
                    provider.shutdown()
                    provider.server_close()
                    worker.join(2)


if __name__ == '__main__':
    unittest.main()
