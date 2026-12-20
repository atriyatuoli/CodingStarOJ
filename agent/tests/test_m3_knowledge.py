import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

from problem_agent.context import ContextBuilder, ContextOverflow, encoded_size
from problem_agent.domain import Exploration, TaskEvent, TransitionDenied
from problem_agent.knowledge.cards import METHODS
from problem_agent.knowledge.provider import DIM, SiliconFlow, ProviderError
from problem_agent.knowledge.retrieval import Hit, Retriever, Result, fuse
from problem_agent.tools import Denied, validate, execute, available
from problem_agent.config import MYSQL_DIR
from problem_agent.loop import AgentLoop
from problem_agent.infrastructure.external import FunctionModel
from problem_agent.runtime import ProblemAgent
from uuid import uuid4


class KnowledgeTests(unittest.TestCase):
    def setUp(self):
        self.state = Exploration("task", "root", source="private-source", feedback="private-error")
        self.search = Mock()
        self.search.search.return_value = Result([Hit("prefix", "untrusted", 1)], "bm25", 4)

    def test_solver_isolated_before_any_io(self):
        public = dict(statement="public statement", samples=[1], answer="private-answer", plan="private")
        ctx = ContextBuilder(self.search, ["COMPILE_ERROR"]).build(
            self.state, "private", role="solver", public=public)
        self.assertNotIn("private", json.dumps(ctx))
        self.assertFalse(ctx["tools"])
        self.assertFalse(self.search.mock_calls)
        with self.assertRaises(PermissionError):
            Retriever(self.search).search("query", role="solver")
        with self.assertRaises(PermissionError):
            Retriever(self.search).search("query", role="explorer", scope="corpus")
        self.assertFalse(self.search.mock_calls)

    def test_context_budget_and_caching(self):
        base = ContextBuilder().build(self.state, "private")
        small = ContextBuilder(self.search, ["COMPILE_ERROR"], budget=encoded_size(base)+2048)
        self.assertEqual(small.build(self.state, "private"), base)
        with self.assertRaises(ContextOverflow):
            small.build(self.state, "much longer private")
        self.assertNotIn("private", str(self.search.search.call_args))
        large = ContextBuilder(self.search, ["COMPILE_ERROR"])
        for _ in range(2):
            data = json.loads(large.build(self.state, "private")["messages"][1]["content"])
            self.assertEqual(data["references"][0]["text"], METHODS["prefix"].text())
            self.assertEqual(len(data["lessons"]), 1)
        self.assertEqual(self.search.search.call_count, 2)

    def test_tool_policy_and_replay(self):
        state = Exploration("t", "r")
        state.apply(TaskEvent(1, "CREATE", None))
        call = dict(name="search_knowledge", arguments={"topic": "prefix"})
        with self.assertRaises(Denied):
            validate(state, dict(call, arguments={"topic": "prefix", "scope": "corpus"}))
        with self.assertRaises(Denied):
            validate(state, call, "solver")
        for seq in (2, 3):
            action, result = execute(*validate(state, call), state, None, "request", self.search)
            state.apply(TaskEvent(seq, action, json.dumps(result)))
        self.assertEqual(state.references, ["prefix"])
        self.assertNotIn("search_knowledge", available(state))
        self.assertNotIn("untrusted", json.dumps(state.snapshot()))

    @patch("problem_agent.infrastructure.external.ProviderQuota")
    @patch("problem_agent.infrastructure.external.post")
    def test_model_payload_and_reload(self, post, quota):
        cfg = Mock(llm_base="https://example.invalid", api_key="fixture")
        post.return_value = {"choices": [{"message": {"tool_calls": [{
            "type": "function", "function": {"name": "search_knowledge",
                                            "arguments": '{"topic":"prefix"}'}}]}}]}
        state = Exploration("t", "r")
        state.apply(TaskEvent(1, "CREATE", None))
        reply = FunctionModel(cfg, ContextBuilder(self.search)).decide(state, "prefix sums", "req1")
        self.assertEqual(reply["passive"], (["prefix"], "bm25"))
        state.apply(TaskEvent(2, "MODEL_RESULT", json.dumps(reply)))
        FunctionModel(cfg, ContextBuilder(self.search)).decide(state, "prefix sums", "req2")
        self.assertEqual(self.search.search.call_count, 1)
        body = post.call_args.args[2]
        self.assertIn("search_knowledge", [t["function"]["name"] for t in body["tools"]])
        self.assertEqual(json.loads(body["messages"][1]["content"])["references"][0]["id"], "prefix")
        self.assertNotIn("untrusted", body["messages"][1]["content"])

    def test_sparse_fallback_after_unavailable_backend(self):
        backend = Mock()
        backend.call.side_effect = TimeoutError()
        provider = Mock()
        result = Retriever(backend, provider).search("query", role="explorer")
        self.assertEqual(result.hits, [])
        self.assertEqual(result.fallback, "sparse_unavailable")
        self.assertFalse(provider.mock_calls)

    def test_rrf_dedup_and_failures(self):
        x, y = Hit("x", "a", 99), Hit("y", "b", 0)
        self.assertEqual([h.id for h in fuse([x, y], [y, y])], ["y", "x"])
        provider = Mock()
        retriever = Retriever(Mock(), provider)
        retriever.fetch = Mock(side_effect=[[x,y], [x,y], [y], [x,y], [y]])
        provider.embed.side_effect = [ProviderError(), [[1]], [[1]]]
        provider.rerank.side_effect = [TimeoutError(), [(1, .7), (0, .3)]]
        self.assertEqual(retriever.search("term", role="explorer").mode, "bm25")
        self.assertEqual(retriever.search("term", role="explorer").mode, "hybrid")
        ranked = retriever.search("term", role="explorer")
        self.assertEqual(ranked.mode, "rerank")
        self.assertEqual(ranked.hits[0].id, "x")

    def test_only_free_models_reorder_and_validate_response(self):
        provider = SiliconFlow("fixture")
        provider.request = Mock(side_effect=[
            {"data": [{"index": 1, "embedding": [2]*DIM}, {"index": 0, "embedding": [1]*DIM}]},
            {"results": [{"index": 0, "relevance_score": .4}]},
            {"data": [{"index": 0, "embedding": [1]}]},
            {"results": [{"index": 1, "relevance_score": 1}]},
        ])
        self.assertEqual(provider.embed(["first","second"])[0][0], 1)
        self.assertEqual(provider.rerank("q", ["a"]), [(0, .4)])
        self.assertEqual([call.args[1]["model"] for call in provider.request.call_args_list],
                         ["BAAI/bge-m3", "BAAI/bge-reranker-v2-m3"])
        with self.assertRaises(ProviderError):
            provider.embed(["x"])
        with self.assertRaises(ProviderError):
            provider.rerank("q", ["x"])

    def test_cached_embeddings(self):
        from problem_agent.knowledge.index import vectors
        with tempfile.TemporaryDirectory() as folder, patch("problem_agent.knowledge.index.DATA", Path(folder)):
            provider = Mock()
            provider.embed.return_value = [[.1] * DIM]
            items = [{"text": "test"}]
            vectors(provider, items)
            vectors(provider, items)
            self.assertEqual(provider.embed.call_count, 1)

    @unittest.skipUnless((MYSQL_DIR / ".env").exists() or os.getenv("PROBLEM_MYSQL_HOST"), "requires MySQL")
    def test_memory_teacher_confirmation_and_isolation(self):
        from test_problem_agent_loop import fixture
        with patch.dict(os.environ, PROBLEM_MYSQL_TEST="1"):
            agent = ProblemAgent(owner=uuid4().hex)
            task = agent.create(uuid4().hex, "test")["task_id"]
            try:
                with self.assertRaises(TransitionDenied):
                    agent.approve_lessons(task)
                model, judge = fixture()
                AgentLoop(agent, model, judge).run(task)
                self.assertEqual(agent.lessons(), [])
                for _ in range(2):
                    self.assertEqual(agent.approve_lessons(task), ["COMPILE_ERROR"])
                self.assertEqual(ProblemAgent(agent.store, owner=agent.owner).lessons(), ["COMPILE_ERROR"])
                self.assertEqual(ProblemAgent(agent.store, owner=uuid4().hex).lessons(), [])
                self.assertEqual(sum(e["last_action"] == "LESSON_APPROVED" for e in agent.history(task)), 1)
            finally:
                with agent.store.transaction() as cur:
                    cur.execute("DELETE FROM events WHERE task_id=%s", (task,))
                    cur.execute("DELETE FROM tasks WHERE id=%s", (task,))
