"""Verify shutdown at the actual process/HTTP boundary, including real workflow threads."""
from concurrent.futures import ThreadPoolExecutor
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
from threading import Event, Thread
import time
import unittest
from urllib import request

from test_problem_generation import draft_payload, plan_payload, request_payload


class AgentProcessShutdownTests(unittest.TestCase):
    def test_stop_deadline_bounds_real_parallel_generation_and_reports_uncertainty(self) -> None:
        parallel_started, release_model = Event(), Event()

        class ModelBoundary(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def do_POST(self):
                payload = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
                stage = payload['response_format']['json_schema']['name']
                if stage in ('xcpc_problem_draft', 'xcpc_statement_samples'):
                    result = draft_payload()
                elif stage == 'xcpc_solution_plan':
                    result = plan_payload()
                else:
                    parallel_started.set()
                    release_model.wait(15)
                    result = {}
                body = json.dumps({'choices': [{'message': {'content': json.dumps(result)}}]}).encode()
                try:
                    self.send_response(200)
                    self.send_header('Content-Length', str(len(body)))
                    self.end_headers()
                    self.wfile.write(body)
                except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                    pass

        model = ThreadingHTTPServer(('127.0.0.1', 0), ModelBoundary)
        model.daemon_threads = True
        model_thread = Thread(target=model.serve_forever, daemon=True)
        model_thread.start()
        with socket.socket() as reservation:
            reservation.bind(('127.0.0.1', 0))
            port = reservation.getsockname()[1]
        agent = None
        with tempfile.TemporaryDirectory() as directory, ThreadPoolExecutor(max_workers=1) as requests:
            stop_file = Path(directory) / 'instance.stop'
            environment = dict(os.environ, AGENT_HOST='127.0.0.1', AGENT_PORT=str(port),
                AGENT_API_TOKEN='process-shutdown-test-token', NACOS_ENABLED='false', RAG_ENABLED='false',
                LLM_BASE_URL=f'http://127.0.0.1:{model.server_port}/v1', LLM_API_KEY='test-key', LLM_MODEL='test-model',
                LLM_STRUCTURED_OUTPUT='true', LLM_PROBLEM_STAGE_TIMEOUT_SECONDS='30', LLM_TIMEOUT_SECONDS='30',
                LLM_MAX_TRANSPORT_RETRIES='0', LLM_WORKFLOW_MAX_PARALLEL_STAGES='4', AGENT_MAX_CONCURRENT_REQUESTS='4',
                AGENT_STOP_FILE=str(stop_file), AGENT_SHUTDOWN_GRACE_SECONDS='0.1', PYTHONUNBUFFERED='1')
            with (Path(directory) / 'agent.log').open('w+b') as log:
                try:
                    agent = subprocess.Popen([sys.executable, '-m', 'codingstar_agent'],
                        cwd=Path(__file__).resolve().parents[1], env=environment, stdout=log, stderr=subprocess.STDOUT)
                    deadline = time.monotonic() + 8
                    while time.monotonic() < deadline:
                        try:
                            with request.urlopen(f'http://127.0.0.1:{port}/ready', timeout=0.2) as response:
                                if response.status == 200:
                                    break
                        except OSError:
                            time.sleep(0.05)
                    else:
                        self.fail('Agent did not become ready')

                    def generate():
                        req = request.Request(f'http://127.0.0.1:{port}/v1/problems/generate',
                            data=json.dumps(request_payload()).encode(),
                            headers={'Content-Type': 'application/json', 'X-Agent-Token': 'process-shutdown-test-token'})
                        try:
                            with request.urlopen(req, timeout=15) as response:
                                response.read()
                        except OSError:
                            pass

                    pending = requests.submit(generate)
                    self.assertTrue(parallel_started.wait(5), 'Actual workflow must reach its parallel model stages')
                    stop_file.touch()
                    try:
                        agent.wait(timeout=3)
                    except subprocess.TimeoutExpired:
                        self.fail('Agent process outlived its drain deadline while model workers remained blocked')
                    self.assertEqual(agent.returncode, 2)
                    log.seek(0)
                    self.assertIn(b'in-flight results may be uncertain', log.read())
                    pending.result(timeout=2)
                finally:
                    release_model.set()
                    if agent is not None and agent.poll() is None:
                        agent.kill()
                        agent.wait(timeout=3)
                    model.shutdown()
                    model.server_close()
                    model_thread.join(timeout=2)
