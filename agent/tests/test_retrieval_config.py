import tomllib
import unittest
from unittest.mock import Mock

from problem_agent.knowledge.index import collection
from problem_agent.knowledge.provider import CONFIG, DIM, EMBED, RERANK, ProviderError, Providers
from problem_agent.knowledge.retrieval import Retriever


class RetrievalConfigTests(unittest.TestCase):
    def setUp(self):
        self.config = tomllib.loads(CONFIG.read_text(encoding="utf-8"))
        self.config.update(embedding_provider="qwen", rerank_provider="qwen", fallback_to_siliconflow=True)
        self.config["qwen"].update(endpoint="qianwen-beijing", embedding_model="qwen3.7-text-embedding",
                                   rerank_model="qwen3-rerank")
        self.env = {"DASHSCOPE_API_KEY": "q-key", "SILICONFLOW_API_KEY": "s-key"}
        self.backend = Mock(database="problem_agent")
        self.ready = True
        self.indices = []

        def call(route, **body):
            name = body["collectionName"]
            if route == "entities/query":
                return [{"count(*)": 24 if self.ready or "bm25" in name else 0}]
            self.indices.append(name)
            return [{"id": "prefix", "distance": 1}]

        self.backend.call.side_effect = call

    def setup_clients(self):
        self.providers = Providers(self.config, self.env)
        self.q = self.providers.clients["qwen"]
        self.s = self.providers.clients["siliconflow"]
        self.q.request = Mock()
        self.s.request = Mock()
        self.vector = {"data": [{"index": 0, "embedding": [1.0] * DIM}]}
        self.scores = {"results": [{"index": 0, "relevance_score": .9}]}
        self.retriever = Retriever(self.backend, self.providers)

    def search(self):
        return self.retriever.search("prefix sum", role="explorer")

    def test_openai_embedding_and_siliconflow_rerank(self):
        self.config.update(embedding_provider="openai", rerank_provider="siliconflow")
        self.env["OPENAI_API_KEY"] = "fixture"
        self.setup_clients()
        client = self.providers.clients["openai"]
        client.request = Mock(return_value=self.vector)
        self.s.request.return_value = self.scores
        result = self.search()
        self.assertEqual(result.embedding_model, "text-embedding-3-small")
        self.assertEqual(result.rerank_model, RERANK)
        self.assertEqual(self.indices[-1], "m3_methods_openai_3_small_1024_dense_v1")
        client.request.assert_called_once_with("embeddings", {
            "model": "text-embedding-3-small", "input": ["prefix sum"],
            "dimensions": 1024, "encoding_format": "float"})
        client.embed(["document"], input_type="document")
        self.assertNotIn("input_type", client.request.call_args.args[1])

    def test_openai_only_supported_for_embedding(self):
        self.config.update(rerank_provider="openai")
        with self.assertRaisesRegex(ValueError, "rerank_provider"):
            self.setup_clients()

    def test_flash_uses_separate_index_and_qwen37_reranker(self):
        self.config["qwen"].update(embedding_model="qwen3.7-text-embedding-flash",
                                   rerank_model="qwen3.7-text-rerank")
        self.setup_clients()
        self.q.request.side_effect = [self.vector, {"output": self.scores}]
        result = self.search()
        self.assertEqual(self.indices, ["m3_methods_bm25_v1", "m3_methods_qwen37_flash_dense_v1"])
        self.assertEqual(result.embedding_model, "qwen3.7-text-embedding-flash")
        self.assertEqual(result.rerank_model, "qwen3.7-text-rerank")
        self.assertEqual([call.args[1]["model"] for call in self.q.request.call_args_list],
                         [result.embedding_model, result.rerank_model])
        self.s.request.assert_not_called()

    def test_qwen_first_and_protocols(self):
        self.setup_clients()
        self.q.request.side_effect = [self.vector, {"output": self.scores}]
        result = self.search()
        self.assertEqual(result.mode, "rerank")
        self.assertEqual(result.fallback, "")
        self.s.request.assert_not_called()
        self.assertEqual(self.q.base, "https://cn-beijing.maas.qianwenaiapi.com/")
        self.assertEqual(self.indices, ["m3_methods_bm25_v1", "m3_methods_qwen37_dense_v1"])
        embed, rank = self.q.request.call_args_list
        self.assertEqual(embed.args[0], "compatible-mode/v1/embeddings")
        self.assertEqual(embed.args[1]["dimensions"], 1024)
        self.assertEqual(rank.args[1]["input"]["query"], "prefix sum")
        self.assertEqual(rank.args[1]["parameters"]["top_n"], 1)

    def test_only_failed_stage_falls_back(self):
        self.setup_clients()
        self.q.request.side_effect = [self.vector, ProviderError("timeout")]
        self.s.request.return_value = self.scores
        result = self.search()
        self.assertEqual(result.rerank_model, RERANK)
        self.assertEqual(result.embedding_model, self.q.embedding_model)
        self.assertEqual(self.s.request.call_count, 1)

    def test_failed_qwen_embedding_recomputes_with_bge(self):
        self.setup_clients()
        self.q.request.side_effect = [ProviderError("timeout"), {"output": self.scores}]
        self.s.request.return_value = self.vector
        result = self.search()
        self.assertEqual(result.embedding_model, EMBED)
        self.assertEqual(result.rerank_model, "qwen3-rerank")
        self.assertEqual(self.indices[-1], "m3_methods_dense_v1")

    def test_missing_index_skips_paid_embedding(self):
        self.ready = False
        self.setup_clients()
        self.q.request.return_value = {"output": self.scores}
        self.s.request.return_value = self.vector
        self.assertEqual(self.search().fallback, "dense_index_incomplete")
        self.assertEqual(self.q.request.call_count, 1)
        self.assertEqual(self.indices[-1], "m3_methods_dense_v1")

    def test_missing_key_can_disable_fallback(self):
        del self.env["DASHSCOPE_API_KEY"]
        self.config["fallback_to_siliconflow"] = False
        self.setup_clients()
        self.assertEqual(self.search().mode, "bm25")
        self.s.request.assert_not_called()

    def test_independent_switches(self):
        self.config["embedding_provider"] = "siliconflow"
        self.setup_clients()
        self.s.request.return_value = self.vector
        self.q.request.return_value = {"output": self.scores}
        self.assertEqual(self.search().rerank_model, "qwen3-rerank")
        self.assertEqual(self.indices[-1], "m3_methods_dense_v1")
        self.assertEqual(self.q.request.call_count, 1)
        self.assertNotEqual(collection("methods", True, "text-embedding-v4"),
                            collection("methods", True, self.q.embedding_model))

    def test_untrusted_host_rejected(self):
        self.config["qwen"]["endpoint"] = "https://invalid.example"
        with self.assertRaises(ValueError):
            self.setup_clients()

    def test_voyage_lite_scopes_inputs_and_uses_separate_index(self):
        self.config.update(embedding_provider="voyage", rerank_provider="voyage")
        self.env["VOYAGE_API_KEY"] = "fixture"
        self.setup_clients()
        client = self.providers.clients["voyage"]
        client.request = Mock(side_effect=[self.vector, self.vector, {"data": self.scores["results"]}])
        client.embed(["sample"], input_type="document")
        result = self.search()
        doc, query, rank = client.request.call_args_list
        self.assertEqual(doc.args[1]["input_type"], "document")
        self.assertEqual(query.args[1]["input_type"], "query")
        self.assertEqual(query.args[1]["output_dimension"], 1024)
        self.assertEqual(rank.args[1]["top_k"], 1)
        self.assertEqual(result.embedding_model, "voyage-4-lite")
        self.assertEqual(result.rerank_model, "rerank-3-lite")
        self.assertEqual(self.indices[-1], "m3_methods_voyage4_lite_dense_v1")
        self.s.request.assert_not_called()
        self.q.request.assert_not_called()

    def test_voyage_missing_index_falls_back_only_for_embedding(self):
        self.config.update(embedding_provider="voyage", rerank_provider="voyage")
        self.env["VOYAGE_API_KEY"] = "fixture"
        self.ready = False
        self.setup_clients()
        client = self.providers.clients["voyage"]
        client.request = Mock(return_value={"data": self.scores["results"]})
        self.s.request.return_value = self.vector
        result = self.search()
        self.assertEqual(result.embedding_model, EMBED)
        self.assertEqual(result.rerank_model, "rerank-3-lite")
        self.assertEqual(result.fallback, "dense_index_incomplete")
        self.q.request.assert_not_called()
