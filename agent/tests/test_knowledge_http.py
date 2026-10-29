from __future__ import annotations

import json
import os
from pathlib import Path
import socket
import subprocess
import sys
from tempfile import TemporaryDirectory
from threading import Thread
import time
import unittest
from dataclasses import replace
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib import request, error
from codingstar_agent.knowledge import MilvusKnowledgeBase
from test_knowledge import configured
from test_workflow import generation_request
from test_workflow import ScriptedLlmClient, Step, FakeClock
from codingstar_agent.knowledge import RetrievalResult, KnowledgeHit
from codingstar_agent.llm_client import LlmError
from codingstar_agent.server import AgentServer
from test_schemas import valid_request


class KnowledgeHttpTests(unittest.TestCase):
    def test_failed_model_workflow_returns_only_its_safe_known_retrieval_summary(self):
        configuration = configured(agent_api_token='fixture-token')
        clock = FakeClock()
        client = ScriptedLlmClient(configuration, [Step(error=LlmError('controlled model failure'))], clock)
        known = RetrievalResult('HIT', (KnowledgeHit('kt_' + '1' * 24, 'Safe title', 'rules.md',
            'a' * 16, 1.0, 'PRIVATE_REFERENCE_SENTINEL'),))
        client.retrieve_knowledge = lambda *_: known
        server = AgentServer(('127.0.0.1', 0), configuration, generate=client.generate)
        thread = Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            req = request.Request(f'http://127.0.0.1:{server.server_port}/v1/test-cases/generate',
                data=json.dumps(valid_request()).encode(),
                headers={'Content-Type': 'application/json', 'X-Agent-Token': 'fixture-token'})
            with self.assertRaises(error.HTTPError) as failure:
                request.urlopen(req, timeout=3)
            with failure.exception as response:
                self.assertEqual(response.status, 502)
                body = json.load(response)
            self.assertEqual(body['_meta']['retrieval']['status'], 'HIT')
            self.assertEqual(body['_meta']['retrieval']['sources'][0]['revision'], 'a' * 16)
            self.assertNotIn('PRIVATE_REFERENCE_SENTINEL', json.dumps(body))
            self.assertEqual(len(client.payloads), 1)
        finally:
            server.shutdown(); server.server_close(); thread.join()

    def test_missing_shared_sync_state_degrades_without_leaking_connection_details(self):
        database = MilvusKnowledgeBase(configured(llm_quota_redis_url='redis://127.0.0.1:1/0'))
        result = database.retrieve(generation_request(), .2)
        self.assertEqual(result.status, 'UNAVAILABLE')
        self.assertEqual(result.audit()['sources'], [])
        self.assertNotIn('127.0.0.1', json.dumps(result.audit()))

    def test_slow_milvus_body_consumes_only_the_remaining_lookup_budget(self):
        class Milvus(BaseHTTPRequestHandler):
            def log_message(self, *_): pass
            def do_POST(self):
                self.rfile.read(int(self.headers.get('Content-Length', '0')))
                body = b'{"code":0,"data":[]}'
                self.send_response(200)
                self.send_header('Content-Length', str(len(body)))
                self.end_headers()
                try:
                    for value in body:
                        self.wfile.write(bytes([value]))
                        self.wfile.flush()
                        time.sleep(.05)
                except (BrokenPipeError, ConnectionError): pass
        server = ThreadingHTTPServer(('127.0.0.1', 0), Milvus)
        thread = Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            database = MilvusKnowledgeBase(configured(milvus_uri=f'http://127.0.0.1:{server.server_port}',
                milvus_timeout_seconds=.15))
            started = time.monotonic()
            result = database.retrieve(generation_request(), .15)
            elapsed = time.monotonic() - started
            self.assertEqual(result.status, 'UNAVAILABLE')
            self.assertLess(elapsed, .6)
        finally:
            server.shutdown()
            server.server_close()
            thread.join()

    def test_sync_cli_requires_confirmation_before_contacting_milvus(self):
        calls = []
        class Milvus(BaseHTTPRequestHandler):
            def log_message(self, *_): pass
            def do_POST(self):
                calls.append(self.path)
                self.send_response(503)
                self.send_header('Content-Length', '0')
                self.end_headers()
        database = ThreadingHTTPServer(('127.0.0.1', 0), Milvus)
        thread = Thread(target=database.serve_forever, daemon=True)
        thread.start()
        try:
            env = dict(os.environ, NACOS_ENABLED='false', RAG_ENABLED='true',
                MILVUS_URI=f'http://127.0.0.1:{database.server_port}', MILVUS_TOKEN='fixture-secret')
            result = subprocess.run([sys.executable, '-m', 'codingstar_agent.knowledge', 'sync'],
                env=env, capture_output=True, text=True, timeout=8)
            self.assertNotEqual(result.returncode, 0)
            self.assertEqual(calls, [])
            self.assertIn('--confirm-sync', result.stderr)
            self.assertNotIn('fixture-secret', result.stderr)
        finally:
            database.shutdown()
            database.server_close()
            thread.join()

    def test_two_normal_agent_starts_never_synchronize_even_with_the_legacy_flag(self):
        calls = []

        class Milvus(BaseHTTPRequestHandler):
            def log_message(self, *_): pass
            def do_POST(self):
                calls.append(self.path)
                self.rfile.read(int(self.headers.get('Content-Length', '0')))
                self.send_response(503)
                self.send_header('Content-Length', '0')
                self.end_headers()

        database = ThreadingHTTPServer(('127.0.0.1', 0), Milvus)
        thread = Thread(target=database.serve_forever, daemon=True)
        thread.start()
        processes = []
        try:
            with TemporaryDirectory() as temporary:
                for index in range(2):
                    with socket.socket() as probe:
                        probe.bind(('127.0.0.1', 0))
                        port = probe.getsockname()[1]
                    stop = Path(temporary) / f'stop-{index}'
                    env = dict(os.environ, AGENT_HOST='127.0.0.1', AGENT_PORT=str(port),
                        AGENT_API_TOKEN='fixture-agent-token', LLM_BASE_URL='http://127.0.0.1:1',
                        LLM_API_KEY='fixture', LLM_MODEL='fixture', RAG_ENABLED='true',
                        RAG_SYNC_ON_START='true', MILVUS_URI=f'http://127.0.0.1:{database.server_port}',
                        MILVUS_TOKEN='fixture-secret', NACOS_ENABLED='false', AGENT_STOP_FILE=str(stop),
                        AGENT_SHUTDOWN_GRACE_SECONDS='1', PYTHONIOENCODING='utf-8')
                    process = subprocess.Popen([sys.executable, '-m', 'codingstar_agent'], env=env,
                        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                    processes.append((process, stop))
                    deadline = time.monotonic() + 12
                    while time.monotonic() < deadline:
                        self.assertIsNone(process.poll(), 'Agent exited before readiness')
                        try:
                            with request.urlopen(f'http://127.0.0.1:{port}/ready', timeout=.3) as response:
                                if json.load(response)['ready']: break
                        except OSError: pass
                        time.sleep(.05)
                    else: self.fail('Agent did not become ready')
                self.assertEqual(calls, [], 'Normal starts must not mutate or query the index')
                for process, stop in processes:
                    stop.touch()
                    self.assertEqual(process.wait(timeout=8), 0)
        finally:
            for process, _ in processes:
                if process.poll() is None:
                    process.terminate()
                    process.wait(timeout=5)
            database.shutdown()
            database.server_close()
            thread.join()


if __name__ == '__main__': unittest.main()
