from __future__ import annotations

from concurrent.futures import ThreadPoolExecutor
from dataclasses import replace
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from threading import Event, Lock, Thread
import time
import unittest
from urllib import error, request
from uuid import uuid4

from codingstar_agent.quota import ProviderQuota
from codingstar_agent.server import AgentServer
from test_input_spec import valid_spec
from test_llm_client import settings
from test_schemas import valid_request


@unittest.skipUnless(os.getenv('CODINGSTAR_TEST_QUOTA_REDIS_URL'), 'requires an isolated shared-quota Redis fixture')
class ProviderQuotaHttpTests(unittest.TestCase):
    def setUp(self) -> None:
        self.release = Event()
        self.entered = Event()
        self.lock = Lock()
        self.calls = self.active = self.peak = 0
        fixture = self

        class Model(BaseHTTPRequestHandler):
            def do_POST(self):
                self.rfile.read(int(self.headers['Content-Length']))
                with fixture.lock:
                    fixture.calls += 1
                    fixture.active += 1
                    fixture.peak = max(fixture.peak, fixture.active)
                fixture.entered.set()
                result = json.dumps({'choices': [{'message': {'content': json.dumps({'inputSpec': valid_spec(), 'assumptions': []})}}]}).encode()
                try:
                    self.send_response(200)
                    self.send_header('Content-Length', str(len(result)))
                    self.end_headers()
                    fixture.release.wait(5)
                    self.wfile.write(result)
                except (BrokenPipeError, ConnectionError):
                    pass
                finally:
                    with fixture.lock:
                        fixture.active -= 1

            def log_message(self, *args):
                pass

        self.model = ThreadingHTTPServer(('127.0.0.1', 0), Model)
        self.threads = []
        self.start(self.model)
        self.config = replace(settings(), agent_api_token='fixture', llm_timeout_seconds=3,
            llm_max_response_bytes=4096, llm_base_url=f'http://127.0.0.1:{self.model.server_port}/v1',
            llm_quota_redis_url=os.environ['CODINGSTAR_TEST_QUOTA_REDIS_URL'],
            llm_quota_scope='codingstar:ai:test:' + uuid4().hex, llm_provider_max_concurrent=1)
        self.quota = ProviderQuota(self.config)
        self.quota.initialize(confirm_idle=True)
        self.agents = [AgentServer(('127.0.0.1', 0), self.config) for _ in range(2)]
        for agent in self.agents:
            self.start(agent)

    def start(self, server):
        thread = Thread(target=server.serve_forever, daemon=True)
        thread.start()
        self.threads.append(thread)

    def tearDown(self) -> None:
        self.release.set()
        for server in [*self.agents, self.model]:
            server.shutdown()
            server.server_close()
        for thread in self.threads:
            thread.join(2)
        # Controlled model has stopped. Only this fixture's unique key is removed.
        self.quota.client.delete(self.config.llm_quota_scope)
        self.quota.client.close()

    def post(self, agent, duration_ms=2500):
        headers = {'X-Agent-Token': 'fixture', 'Content-Type': 'application/json', 'X-AI-Protocol': '1',
            'X-AI-Task': 'tcg_quota', 'X-AI-Attempt': '1', 'X-AI-Request': str(uuid4()),
            'X-AI-Deadline-Ms': str(int(time.time() * 1000) + duration_ms)}
        call = request.Request(f'http://127.0.0.1:{agent.server_port}/v1/input-spec/extract', headers=headers,
            data=json.dumps({'problem': valid_request()['problem']}).encode(), method='POST')
        try:
            with request.build_opener(request.ProxyHandler({})).open(call, timeout=4) as response:
                return response.status, json.load(response)
        except error.HTTPError as response:
            return response.code, json.load(response)

    def test_adding_an_agent_does_not_increase_the_shared_provider_concurrency(self):
        with ThreadPoolExecutor(max_workers=1) as executor:
            first = executor.submit(self.post, self.agents[0])
            self.assertTrue(self.entered.wait(1))
            self.assertEqual(self.post(self.agents[1])[0], 429)
            self.assertEqual(self.calls, 1)
            self.release.set()
            self.assertEqual(first.result(timeout=3)[0], 200)
        self.assertEqual(self.post(self.agents[1])[0], 200)
        self.assertEqual(self.calls, 2)
        self.assertEqual(self.peak, 1)

    def test_a_local_timeout_does_not_free_a_possibly_running_provider_call(self):
        self.assertEqual(self.post(self.agents[0], 200)[0], 504)
        self.assertTrue(self.entered.is_set())
        self.assertEqual(self.post(self.agents[1])[0], 429)
        self.assertEqual(self.calls, 1)

    def test_lost_quota_state_fails_closed_instead_of_resetting_the_provider_limit(self):
        self.quota.client.delete(self.config.llm_quota_scope)
        self.assertEqual(self.post(self.agents[1])[0], 502)
        self.assertEqual(self.calls, 0)


if __name__ == '__main__':
    unittest.main()
