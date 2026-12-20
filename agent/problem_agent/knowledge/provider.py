"""Independent provider preferences for embeddings and reranking."""
import json
import math
import os
from pathlib import Path
import re
import time
import tomllib
from urllib.error import HTTPError
from urllib.request import Request, build_opener

from ..config import ROOT, SERVICE_FILE, read_env
from ..infrastructure.milvus import NoRedirect

EMBED = "BAAI/bge-m3"
RERANK = "BAAI/bge-reranker-v2-m3"
VOYAGE_EMBED = "voyage-4-lite"
OPENAI_EMBED = "text-embedding-3-small"
DIM = 1024
CONFIG = Path(__file__).with_name("retrieval.toml")
INDEX_KEYS = {
    EMBED: "dense",
    VOYAGE_EMBED: "voyage4_lite_dense",
    OPENAI_EMBED: "openai_3_small_1024_dense",
    "qwen3.7-text-embedding": "qwen37_dense",
    "qwen3.7-text-embedding-flash": "qwen37_flash_dense",
    "text-embedding-v4": "qwen_v4_dense",
}


class ProviderError(RuntimeError):
    pass


class Provider:
    def __init__(self, key):
        self.key = key
        self.calls = self.tokens = 0

    def request(self, route, body):
        req = Request(self.base + route, json.dumps(body).encode(),
                      {"Authorization": "Bearer " + self.key, "Content-Type": "application/json"})
        try:
            for attempt in range(3):
                self.calls += 1
                try:
                    with build_opener(NoRedirect()).open(req, timeout=5) as res:
                        payload = json.loads(res.read(4 * 1024 * 1024))
                    if not isinstance(payload, dict):
                        raise ProviderError("Unexpected response")
                    usage = payload.get("usage") or {}
                    self.tokens += int(usage.get("total_tokens", usage.get("input_tokens", 0)))
                    return payload
                except HTTPError as exc:
                    exc.close()
                    if exc.code != 429 or attempt == 2:
                        raise ProviderError(f"{self.name} HTTP {exc.code}") from None
                    time.sleep(2 ** attempt)
        except (OSError, ValueError, TypeError, AttributeError):
            raise ProviderError(f"{self.name} response unavailable") from None

    def embed(self, texts, *, input_type="query"):
        if not 1 <= len(texts) <= 8:
            raise ValueError("Invalid batch size")
        data = self.embedding_request(texts, input_type)
        try:
            pairs = sorted((item["index"], item["embedding"]) for item in data["data"])
            if [idx for idx, _ in pairs] != list(range(len(texts))):
                raise ValueError()
            vectors = [v for _, v in pairs]
            if not all(len(v) == DIM and any(v) and all(math.isfinite(n) for n in v) for v in vectors):
                raise ValueError()
            return vectors
        except (KeyError, TypeError, ValueError, OverflowError):
            raise ProviderError("Invalid vector batch") from None

    def rerank(self, query, documents):
        data = self.rerank_request(query, documents)
        try:
            scores = [(x["index"], float(x["relevance_score"])) for x in data["results"]]
            if sorted(i for i, _ in scores) != list(range(len(documents))) or not all(
                    type(i) is int and math.isfinite(s) for i, s in scores):
                raise ValueError()
            return sorted(scores, key=lambda pair: -pair[1])
        except (KeyError, TypeError, ValueError, OverflowError):
            raise ProviderError("Invalid rerank response") from None


class SiliconFlow(Provider):
    name = "siliconflow"
    base = "https://api.siliconflow.cn/v1/"
    embedding_model = EMBED
    rerank_model = RERANK

    def embedding_request(self, texts, input_type):
        return self.request("embeddings", {"model": EMBED, "input": texts, "encoding_format": "float"})

    def rerank_request(self, query, documents):
        return self.request("rerank", {"model": RERANK, "query": query, "documents": documents,
                                       "top_n": len(documents), "return_documents": False})


class OpenAI(Provider):
    name = "openai"
    base = "https://api.openai.com/v1/"
    embedding_model = OPENAI_EMBED

    def embedding_request(self, texts, input_type):
        return self.request("embeddings", {
            "model": self.embedding_model, "input": texts, "dimensions": DIM, "encoding_format": "float"})


class Voyage(Provider):
    name = "voyage"
    base = "https://api.voyageai.com/v1/"
    embedding_model = VOYAGE_EMBED
    rerank_model = "rerank-3-lite"

    def embedding_request(self, texts, input_type):
        return self.request("embeddings", {
            "model": self.embedding_model, "input": texts, "input_type": input_type,
            "output_dimension": DIM, "truncation": False,
        })

    def rerank_request(self, query, documents):
        response = self.request("rerank", {
            "model": self.rerank_model, "query": query, "documents": documents,
            "top_k": len(documents), "return_documents": False,
        })
        return {"results": response.get("data")}


class Qwen(Provider):
    name = "qwen"

    def __init__(self, key, workspace, embedding_model, rerank_model, endpoint):
        super().__init__(key)
        if endpoint == "qianwen-beijing":
            host = "cn-beijing.maas.qianwenaiapi.com"
        elif endpoint == "dashscope-beijing":
            if workspace and not re.fullmatch(r"[a-zA-Z0-9-]{1,63}", workspace):
                raise ValueError("Invalid DASHSCOPE_WORKSPACE_ID")
            host = f"{workspace}.cn-beijing.maas.aliyuncs.com" if workspace else "dashscope.aliyuncs.com"
        else:
            raise ValueError("Unsupported Qwen endpoint")
        self.base = f"https://{host}/"
        self.embedding_model = embedding_model
        self.rerank_model = rerank_model

    def embedding_request(self, texts, input_type):
        return self.request("compatible-mode/v1/embeddings", {
            "model": self.embedding_model, "input": texts, "dimensions": DIM, "encoding_format": "float"})

    def rerank_request(self, query, documents):
        response = self.request("api/v1/services/rerank/text-rerank/text-rerank", {
            "model": self.rerank_model, "input": {"query": query, "documents": documents},
            "parameters": {"top_n": len(documents), "return_documents": False}})
        return response.get("output") or {}


class Providers:
    def __init__(self, config, env):
        models = config["qwen"]
        embed, rerank = models["embedding_model"], models["rerank_model"]
        if embed not in INDEX_KEYS.keys() - {EMBED, VOYAGE_EMBED, OPENAI_EMBED} or rerank not in {"qwen3-rerank", "qwen3.7-text-rerank"}:
            raise ValueError("Unsupported DashScope model")
        fallback = config["fallback_to_siliconflow"]
        if not isinstance(fallback, bool):
            raise ValueError("fallback_to_siliconflow must be boolean")
        self.clients = {
            "openai": OpenAI(env.get("OPENAI_API_KEY", "").strip()),
            "voyage": Voyage(env.get("VOYAGE_API_KEY", "").strip()),
            "siliconflow": SiliconFlow(env.get("SILICONFLOW_API_KEY", "").strip()),
            "qwen": Qwen(env.get("DASHSCOPE_API_KEY", "").strip(),
                         env.get("DASHSCOPE_WORKSPACE_ID", "").strip(), embed, rerank, models["endpoint"]),
        }
        def chain(field):
            name = config[field]
            if name not in self.clients or not hasattr(self.clients[name], field.replace("_provider", "_model")):
                raise ValueError(f"Unsupported {field}")
            names = [name]
            if name != "siliconflow" and fallback:
                names.append("siliconflow")
            return [self.clients[n] for n in names]
        self.embedders = chain("embedding_provider")
        self.rankers = chain("rerank_provider")

    @property
    def calls(self):
        return sum(c.calls for c in self.clients.values())

    @property
    def tokens(self):
        return sum(c.tokens for c in self.clients.values())


def configured_provider():
    env = {**read_env(ROOT / ".env"), **read_env(SERVICE_FILE), **os.environ}
    with Path(env.get("PROBLEM_RETRIEVAL_CONFIG", CONFIG)).open("rb") as f:
        return Providers(tomllib.load(f), env)


def probe():
    providers = configured_provider()
    results = {}
    for stage, chain in [("embedding", providers.embedders), ("rerank", providers.rankers)]:
        results[stage] = []
        for client in chain:
            row = {"provider": client.name, "model": getattr(client, stage + "_model")}
            results[stage].append(row)
            if not client.key:
                row["status"] = "missing_credentials"
                continue
            try:
                if stage == "embedding":
                    row["dimension"] = len(client.embed(["prefix sum"])[0])
                else:
                    row["top_index"] = client.rerank("interval sum", ["prefix sums", "graph search"])[0][0]
                row["status"] = "ok"
                break
            except ProviderError as error:
                row["status"] = str(error)
    return results
