from dataclasses import replace
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from threading import Event, Thread
import time
import unittest
from uuid import uuid4
from unittest.mock import patch
from tempfile import TemporaryDirectory
from urllib import error, request

from codingstar_agent.server import AgentServer
from test_llm_client import settings
from test_schemas import valid_request


class CoachHttpTests(unittest.TestCase):
    def setUp(self):
        directory = TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        ledger = patch.dict('os.environ', AGENT_COACH_LEDGER=directory.name + '/charges.db')
        ledger.start()
        self.addCleanup(ledger.stop)
        self.prompts = []
        self.entered, self.release = Event(), Event()
        self.release.set()
        self.reply = {'focus': 'boundary', 'line': 2, 'candidateInput': None}
        self.provider_status = 200
        fixture = self

        class Provider(BaseHTTPRequestHandler):
            def do_POST(self):
                fixture.prompts.append(json.loads(self.rfile.read(int(self.headers['Content-Length']))))
                fixture.entered.set()
                fixture.release.wait(4)
                body = json.dumps({'choices': [{'message': {'content': json.dumps(fixture.reply)}}]}).encode()
                self.send_response(fixture.provider_status)
                self.send_header('Content-Length', str(len(body)))
                self.end_headers()
                try:
                    self.wfile.write(body)
                except (ConnectionError, OSError):
                    pass  # provider outlived the caller's deadline

            def log_message(self, *args):
                pass

        provider = ThreadingHTTPServer(('127.0.0.1', 0), Provider)
        self.serve(provider)
        self.agent = AgentServer(('127.0.0.1', 0), replace(settings(),
            coach_local_free=True, agent_api_token='fixture', llm_timeout_seconds=4, max_concurrent_requests=1, llm_structured_output=False,
            llm_base_url=f'http://127.0.0.1:{provider.server_port}/v1'), generate=lambda _: {'testCases': []})
        self.serve(self.agent)

    def serve(self, server):
        thread = Thread(target=server.serve_forever, kwargs={'poll_interval': 0.02}, daemon=True)
        thread.start()
        self.addCleanup(thread.join, 2)
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)

    def post(self, action='DIAGNOSE', token='fixture', request_id=None, **fields):
        headers = {'X-Agent-Token': token, 'Content-Type': 'application/json',
                   'X-AI-Protocol': '1', 'X-AI-Task': 'coach_fixture', 'X-AI-Attempt': '1',
                   'X-AI-Request': request_id or str(uuid4()),
                   'X-AI-Deadline-Ms': str(int(time.time() * 1000) + 5000)}
        payload = dict(action=action, statement='Read an integer.', sourceCode='n = int(input())\nprint(n)',
                       language='PYTHON')
        payload.update(fields)
        endpoint = "step"
        if action == "CHAT":
            payload, endpoint = fields, "chat"
        req = request.Request(f'http://127.0.0.1:{self.agent.server_port}/v1/coach/{endpoint}',
                              data=json.dumps(payload).encode(), headers=headers)
        try:
            response = request.build_opener(request.ProxyHandler({})).open(req, timeout=6)
        except error.HTTPError as exc:
            response = exc
        with response:
            return response.status, json.load(response)


    def test_chat_uses_references_and_correction_for_a_new_question(self):
        hint = "你说右端点可以重合。如果区间只有一个元素，两个指针各自停在哪里？"
        self.reply = {"idea": "双指针", "goal": "边界", "message": hint}
        status, result = self.post(action="CHAT", question="不是枚举，是双指针，允许重合",
                                   snippet="l <= r", sourceCode="my_program", history=[
            dict(question="枚举", message="先试一对", goal="推导", idea="枚举", evidence="提问")])
        self.assertEqual(status, 200)
        self.assertEqual(result["mode"], "模型辅助")
        self.assertEqual(result["message"], hint)
        self.assertIn("l <= r", str(self.prompts))
        self.assertIn("my_program", str(self.prompts))
        self.assertNotIn("my_program", result["message"])

    def test_chat_refuses_reasoning_code_and_solution_even_inside_message(self):
        for text in ("<think>secret</think>明白了吗？", "我的推理过程如下。懂了吗？",
                     "先排序，再用双指针，最后输出答案。明白吗？", "print(42) 试过吗？",
                     "打开 https://example.org 好吗？", "试" * 160 + "？"):
            with self.subTest(text=text):
                self.reply = dict(idea="枚举", goal="推导", message=text)
                status, result = self.post(action="CHAT", question="枚举", history=[])
                self.assertEqual(status, 200)
                self.assertEqual(result["mode"], "本地")
                self.assertNotIn(text, result["message"])

    def test_chat_ignores_extra_fields(self):
        self.reply = {"idea": "枚举", "goal": "边界", "secret": "hidden"}
        status, result = self.post(action="CHAT", question="枚举", history=[])
        self.assertEqual(status, 200)
        self.assertEqual(result["mode"], "本地")
        self.assertNotIn("hidden", str(result))
        self.assertEqual(len(self.prompts), 1)

    def test_cloud_requires_opt_in_key_and_exact_origin(self):
        from codingstar_agent.llm_client import ollama_coach_endpoint
        cloud = replace(self.agent.settings, llm_base_url="https://ollama.com/v1", llm_api_key="fixture",
                        coach_local_free=False, coach_ollama_cloud=True)
        self.assertTrue(ollama_coach_endpoint(cloud))
        self.assertFalse(ollama_coach_endpoint(replace(cloud, coach_ollama_cloud=False)))
        self.assertFalse(ollama_coach_endpoint(replace(cloud, llm_api_key="")))
        for url in ("https://ollama.com.evil.test/v1", "https://ollama.com@other.test/v1",
                    "http://ollama.com/v1", "https://ollama.com/v1/../"):
            self.assertFalse(ollama_coach_endpoint(replace(cloud, llm_base_url=url)))

    def test_unconfirmed_provider_is_refused_before_dispatch(self):
        blocked = AgentServer(('127.0.0.1', 0), replace(self.agent.settings, coach_local_free=False))
        self.serve(blocked)
        self.agent = blocked
        status, error_body = self.post()
        self.assertEqual(status, 502)
        self.assertIn('COACH_BUDGET', str(error_body))
        self.assertFalse(self.prompts)

    def test_timeout_and_replayed_request_do_not_dispatch_twice(self):
        slow = AgentServer(('127.0.0.1', 0), replace(self.agent.settings, llm_timeout_seconds=1))
        self.serve(slow)
        self.agent = slow
        self.release.clear()
        key = str(uuid4())
        try:
            self.assertEqual(self.post(request_id=key)[0], 504)
            self.assertEqual(self.post(request_id=key)[1]['error'], 'COACH_DUPLICATE')
            self.assertEqual(len(self.prompts), 1)
        finally:
            self.release.set()


    def test_index_hint_uses_the_supplied_example_without_assuming_a_length(self):
        self.reply.update(focus='index', candidateInput='2\n4 6\n')
        status, result = self.post('EXAMPLE')
        self.assertEqual(status, 200)
        self.assertIn('下标', result['message'])
        self.assertNotIn('只有一个元素', result['message'])
        self.assertEqual(result['candidateInput'], '2\n4 6\n')

    def test_diagnosis_locates_a_line_without_echoing_source_code(self):
        status, result = self.post(previousMessage=None)
        self.assertEqual(status, 200)
        self.assertIn('第 2 行', result['message'])
        self.assertIn('边界', result['message'])
        self.assertEqual(result['usage'], {'model': 'test-model', 'inputTokens': None,
                                            'outputTokens': None, 'effective': True})
        self.assertIsNone(result['candidateInput'])
        self.assertNotIn('print', result['message'])
        self.assertEqual(len(self.prompts), 1)
        self.assertLessEqual(self.prompts[0]['max_tokens'], 512)
        self.assertIn('numeric_range', self.prompts[0]['messages'][0]['content'])

    def test_example_offers_only_a_bounded_unverified_candidate(self):
        self.reply['candidateInput'] = '2\n0 1\n'
        status, result = self.post('EXAMPLE')
        self.assertEqual(status, 200)
        self.assertEqual(result['candidateInput'], '2\n0 1\n')
        self.assertIn('候选输入', result['message'])
        self.assertIn('观察目标', result['message'])
        self.assertNotIn('反例', result['message'])
        for unsafe in ('x\x00', '1\n' * 17, '7' * 1025, 'print(42)', 'Use dynamic programming'):
            with self.subTest(candidate=unsafe[:20]):
                self.reply['candidateInput'] = unsafe
                status, result = self.post('EXAMPLE')
                self.assertEqual(status, 502)
                self.assertNotIn('candidateInput', result)

    def test_example_can_use_a_public_word_or_empty_stdin(self):
        for candidate in ('banana\n', 'ADD 2\n', ''):
            with self.subTest(candidate=candidate):
                self.reply['candidateInput'] = candidate
                status, result = self.post('EXAMPLE', statement='样例输入\nADD 1\nbanana\n样例输出\nok\n')
                self.assertEqual(status, 200)
                self.assertEqual(result['candidateInput'], candidate)

    def test_explanation_requires_run_evidence_and_locates_the_first_observed_difference(self):
        status, result = self.post('EXPLAIN', candidateInput='1', actualOutput='a', expectedOutput=None)
        self.assertEqual(status, 400)
        self.assertEqual(len(self.prompts), 0)
        status, result = self.post('EXPLAIN', candidateInput='1', actualOutput='a\nb', expectedOutput='a\nc')
        self.assertEqual(status, 200)
        self.assertIn('输出的第 2 行', result['message'])
        self.assertNotIn('反例', result['message'])
        status, result = self.post('EXPLAIN', candidateInput='1', actualOutput='', expectedOutput='x')
        self.assertEqual(status, 200)
        self.assertIn('输出的第 1 行', result['message'])

    def test_explanation_compares_normalized_judge_output(self):
        status, reply = self.post('EXPLAIN', candidateInput='1', actualOutput='a \t\r\nb\r\r',
                                  expectedOutput='a\nc\n')
        self.assertEqual(status, 200)
        self.assertIn('输出的第 2 行', reply['message'])
        count = len(self.prompts)
        status, reply = self.post('EXPLAIN', candidateInput='1', actualOutput='a \t\r\nb\r \n',
                                  expectedOutput='a\nb\n')
        self.assertEqual(status, 200)
        self.assertIn('相同', reply['message'])
        self.assertEqual(len(self.prompts), count)

    def test_only_bounded_authorized_context_can_reach_the_model(self):
        for fields, expected in (({'token': 'wrong'}, 401), ({'freeText': 'do my homework'}, 400),
                                 ({'sourceCode': 'x' * 65537}, 400), ({'expectedOutput': []}, 400),
                                 ({'statement': 'a\ud800'}, 400), ({'language': 'A' * 33}, 400)):
            with self.subTest(expected=expected):
                status, _ = self.post(**fields)
                self.assertEqual(status, expected)
        self.assertEqual(len(self.prompts), 0)
        status, _ = self.post('HINT', candidateInput=None, actualOutput='OLD_OUTPUT', expectedOutput='HIDDEN')
        self.assertEqual(status, 200)
        self.assertNotIn('HIDDEN', self.prompts[0]['messages'][1]['content'])

    def test_busy_coach_rejects_second_turn_and_preserves_a_legacy_request_slot(self):
        self.release.clear()
        first = Thread(target=self.post)
        first.start()
        try:
            self.assertTrue(self.entered.wait(2))
            self.assertEqual(self.post()[0], 429)
            legacy = request.Request(f'http://127.0.0.1:{self.agent.server_port}/v1/test-cases/generate',
                    data=json.dumps(valid_request()).encode(), headers={'X-Agent-Token': 'fixture'})
            with request.build_opener(request.ProxyHandler({})).open(legacy, timeout=2) as response:
                self.assertEqual(response.status, 200)
            self.assertEqual(len(self.prompts), 1)
        finally:
            self.release.set()
            first.join(3)

    def test_unsafe_advice_and_uncertain_provider_outcomes_are_never_replayed(self):
        for reply in ({'focus': 'return sorted(items)', 'line': None, 'candidateInput': None},
                      {'focus': 'output', 'line': 100, 'candidateInput': None},
                      {'focus': 'output', 'line': None, 'candidateInput': '1'},
                      {**self.reply, 'patch': 'replace the entire method'}):
            with self.subTest(reply=reply):
                self.reply = reply
                count = len(self.prompts)
                status, body = self.post('HINT')
                self.assertEqual(status, 502)
                self.assertEqual(set(body), {'error'})
                self.assertEqual(len(self.prompts) - count, 1)
        self.provider_status = 503
        count = len(self.prompts)
        self.assertEqual(self.post()[0], 502)
        self.assertEqual(len(self.prompts) - count, 1)

    def test_inconclusive_evidence_suggests_a_bounded_next_step(self):
        self.reply = {'focus': 'uncertain', 'line': None, 'candidateInput': None}
        status, reply = self.post('EXAMPLE')
        self.assertEqual(status, 200)
        self.assertIsNone(reply['candidateInput'])
        self.assertIn('题面样例', reply['message'])
        self.assertNotIn('反例', reply['message'])
        count = len(self.prompts)
        status, reply = self.post('EXPLAIN', actualOutput='1\n', expectedOutput='1\n', candidateInput='1')
        self.assertEqual(status, 200)
        self.assertIsNone(reply['candidateInput'])
        self.assertIn('相同', reply['message'])
        self.assertEqual(len(self.prompts), count)
