from __future__ import annotations

from concurrent.futures import ThreadPoolExecutor
from dataclasses import replace
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
from threading import Event, Thread
import unittest
from urllib import error, request
from uuid import uuid4

from codingstar_agent.coordination import knowledge_lock_key, redis_client
from codingstar_agent.knowledge import DESCRIPTION, MilvusKnowledgeBase
from codingstar_agent.server import AgentServer
from test_knowledge import configured, hit
from test_workflow import generation_request


@unittest.skipUnless(os.getenv('CODINGSTAR_TEST_QUOTA_REDIS_URL'), 'requires an isolated shared Redis fixture')
class KnowledgeCoordinationHttpTests(unittest.TestCase):
    def test_two_agents_share_a_model_probe_limit_without_limiting_cheap_readiness(self):
        configuration = configured(rag_enabled=False, llm_quota_redis_url=os.environ['CODINGSTAR_TEST_QUOTA_REDIS_URL'],
            llm_quota_scope='codingstar:ai:t24-test:' + uuid4().hex, llm_health_min_interval_seconds=60)
        paid = []
        agents = [AgentServer(('127.0.0.1', 0), configuration, check_ai=lambda: paid.append(1) or True) for _ in range(2)]
        threads = [Thread(target=agent.serve_forever, daemon=True) for agent in agents]
        for thread in threads: thread.start()
        def get(agent, path='/v1/ai/health'):
            req = request.Request(f'http://127.0.0.1:{agent.server_port}' + path,
                headers={'X-Agent-Token': configuration.agent_api_token})
            try:
                with request.urlopen(req, timeout=3) as response: return response.status
            except error.HTTPError as failure:
                status = failure.code
                failure.close()
                return status
        try:
            with ThreadPoolExecutor(max_workers=2) as executor:
                self.assertEqual(sorted(executor.map(get, agents)), [200, 429])
            for agent in agents:
                for _ in range(3):
                    self.assertEqual(get(agent, '/health'), 200)
                    self.assertEqual(get(agent, '/ready'), 200)
            self.assertEqual(paid, [1])
        finally:
            for agent in agents: agent.shutdown(); agent.server_close()
            for thread in threads: thread.join()
            with redis_client(configuration) as connection:
                connection.delete(configuration.llm_quota_scope + ':health-probe')

    def test_sync_cli_serializes_writers_blocks_partial_reads_and_requires_owned_recovery(self):
        entered, release = Event(), Event()
        search_entered, release_search = Event(), Event()
        calls = []
        fail_flush = False
        block_search = False
        class Milvus(BaseHTTPRequestHandler):
            def log_message(self, *_): pass
            def do_POST(self):
                self.rfile.read(int(self.headers.get('Content-Length', '0')))
                calls.append(self.path)
                operation = self.path.rsplit('/', 1)[-1]
                if operation == 'upsert':
                    entered.set()
                    release.wait(10)
                if operation == 'search' and block_search:
                    search_entered.set()
                    release_search.wait(8)
                result = {'code': 0, 'data': {
                    'has': {'has': True}, 'describe': {'description': DESCRIPTION},
                    'query': [], 'search': [hit()],
                }.get(operation, {})}
                if operation == 'flush' and fail_flush: result = {'code': 1}
                body = json.dumps(result).encode()
                self.send_response(200)
                self.send_header('Content-Length', str(len(body)))
                self.end_headers()
                self.wfile.write(body)
        server = ThreadingHTTPServer(('127.0.0.1', 0), Milvus)
        thread = Thread(target=server.serve_forever, daemon=True)
        thread.start()
        process = None
        configuration = configured(milvus_uri=f'http://127.0.0.1:{server.server_port}',
            milvus_collection='t24_' + uuid4().hex,
            llm_quota_redis_url=os.environ['CODINGSTAR_TEST_QUOTA_REDIS_URL'])
        try:
            with TemporaryDirectory() as directory:
                (Path(directory) / 'rules.md').write_text('# Rules\nControlled reference.', encoding='utf-8')
                env = dict(os.environ, NACOS_ENABLED='false', RAG_ENABLED='true',
                    MILVUS_URI=configuration.milvus_uri, MILVUS_TOKEN=configuration.milvus_token,
                    MILVUS_COLLECTION=configuration.milvus_collection, KNOWLEDGE_DIR=directory,
                    LLM_QUOTA_REDIS_URL=configuration.llm_quota_redis_url)
                command = [sys.executable, '-m', 'codingstar_agent.knowledge']
                def cli(*args):
                    return subprocess.run([*command, *args], env=env, capture_output=True, text=True, timeout=8)
                process = subprocess.Popen([*command, 'sync', '--confirm-sync'], env=env,
                    stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                self.assertTrue(entered.wait(6), 'First sync did not reach a write')
                count = len(calls)
                self.assertNotEqual(cli('sync', '--confirm-sync').returncode, 0)
                self.assertEqual(len(calls), count)
                with redis_client(configuration) as connection:
                    self.assertEqual(connection.ttl(knowledge_lock_key(configuration)), -1)
                database = MilvusKnowledgeBase(configuration)
                self.assertEqual(database.retrieve(generation_request(), 1).status, 'UNAVAILABLE')
                self.assertEqual(len(calls), count)
                release.set()
                self.assertEqual(process.wait(timeout=8), 0)
                self.assertEqual(json.loads(cli('sync-status').stdout), None)
                result = database.retrieve(generation_request(), 1)
                self.assertEqual(result.status, 'HIT')
                self.assertEqual(result.audit()['sources'][0]['revision'], 'a' * 16)
                block_search = True
                with ThreadPoolExecutor(max_workers=1) as executor:
                    pending = executor.submit(database.retrieve, generation_request(), 3)
                    self.assertTrue(search_entered.wait(3))
                    self.assertEqual(cli('sync', '--confirm-sync').returncode, 0)
                    release_search.set()
                    self.assertEqual(pending.result(timeout=4).status, 'UNAVAILABLE')
                block_search = False
                fail_flush = True
                self.assertNotEqual(cli('sync', '--confirm-sync').returncode, 0)
                state = json.loads(cli('sync-status').stdout)
                self.assertTrue(state['token'])
                self.assertEqual(database.retrieve(generation_request(), 1).status, 'UNAVAILABLE')
                bad = cli('unlock-sync', '--lock-token', str(uuid4()), '--confirm-sync-stopped')
                self.assertFalse(json.loads(bad.stdout)['released'])
                self.assertNotEqual(cli('unlock-sync', '--lock-token', state['token']).returncode, 0)
                recovered = cli('unlock-sync', '--lock-token', state['token'], '--confirm-sync-stopped')
                self.assertTrue(json.loads(recovered.stdout)['released'])
                self.assertEqual(database.retrieve(generation_request(), 1).status, 'UNAVAILABLE')
                fail_flush = False
                self.assertEqual(cli('sync', '--confirm-sync').returncode, 0)
                self.assertEqual(database.retrieve(generation_request(), 1).status, 'HIT')
        finally:
            release.set()
            release_search.set()
            if process and process.poll() is None: process.terminate(); process.wait(timeout=5)
            server.shutdown(); server.server_close(); thread.join()
            with redis_client(configuration) as connection:
                key = knowledge_lock_key(configuration)
                connection.delete(key, key + ':incomplete', key + ':revision')


if __name__ == '__main__': unittest.main()
