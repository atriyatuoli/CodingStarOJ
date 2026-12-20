"""Retrieval is authorized before using any remote service."""
from dataclasses import dataclass
from time import perf_counter

from ..config import Settings
from ..infrastructure.milvus import Milvus
from .cards import METHODS
from .index import collection
from .provider import EMBED, RERANK, Providers, configured_provider


@dataclass(frozen=True)
class Hit:
    id: str
    text: str
    score: float


@dataclass
class Result:
    hits: list[Hit]
    mode: str
    elapsed_ms: float
    fallback: str = ""
    embedding_model: str = ""
    rerank_model: str = ""


def fuse(*rankings):
    scores, texts = {}, {}
    for ranking in rankings:
        seen = set()
        for rank, item in enumerate(ranking, 1):
            if item.id in seen:
                continue
            seen.add(item.id)
            scores[item.id] = scores.get(item.id, 0) + 1 / (60 + rank)
            texts[item.id] = item.text
    return [Hit(key, texts[key], scores[key]) for key in sorted(scores, key=lambda k: (-scores[k], k))]


class Retriever:
    def __init__(self, backend, provider=None):
        self.backend = backend
        self.provider = provider

    @classmethod
    def configured(cls):
        cfg = Settings.load()
        return cls(Milvus(cfg.milvus_uri, cfg.milvus_token), configured_provider())

    def fetch(self, scope, value, dense=False, model=EMBED):
        result = self.backend.call("entities/search", dbName=self.backend.database,
            collectionName=collection(scope, dense, model), data=[value], limit=30,
            annsField="dense" if dense else "sparse", outputFields=["id", "text"],
            searchParams={"metricType": "COSINE" if dense else "BM25", "params": {}},
            consistencyLevel="Strong")
        hits = []
        for row in result:
            key = row["id"]
            if scope == "methods":
                if key not in METHODS:
                    continue
                # Use known local card text, never substitute arbitrary server text.
                text = METHODS[key].text()
            else:
                text = row["text"]
            hits.append(Hit(key, text, float(row["distance"])))
        return hits

    def ready(self, scope, model):
        # Don't spend query tokens on a missing or partially built alternate index.
        def count(dense):
            data = self.backend.call("entities/query", dbName=self.backend.database,
                                     collectionName=collection(scope, dense, model), filter="",
                                     outputFields=["count(*)"], consistencyLevel="Strong")
            return int(data[0]["count(*)"])
        total = count(True)
        return total > 0 and total == count(False)

    def search(self, query, *, role, scope="methods", mode="rerank", limit=5):
        if (role, scope) not in {("explorer", "methods"), ("reviewer", "corpus")}:
            raise PermissionError("Disallowed knowledge scope")
        if not query.strip() or len(query) > 512 or mode not in ("bm25", "hybrid", "rerank") or not 1 <= limit <= 20:
            raise ValueError("Invalid search")
        start = perf_counter()
        failures = []
        try:
            hits = self.fetch(scope, query)
        except (RuntimeError, OSError, KeyError, ValueError, TypeError):
            return Result([], "unavailable", (perf_counter() - start) * 1000, "sparse_unavailable")
        used, embedding_model, rerank_model = "bm25", "", ""
        configured = isinstance(self.provider, Providers)
        if mode != "bm25":
            for client in self.provider.embedders if configured else [self.provider]:
                if not client or not client.key:
                    failures.append("embedding_missing_credentials")
                    continue
                model = client.embedding_model if configured else EMBED
                try:
                    if model != EMBED and not self.ready(scope, model):
                        failures.append("dense_index_incomplete")
                        continue
                    dense = self.fetch(scope, client.embed([query])[0], True, model)
                    if not dense:
                        raise RuntimeError("Empty dense index")
                    hits = fuse(hits, dense)[:20]
                    used, embedding_model = "hybrid", model
                    break
                except (RuntimeError, OSError, KeyError, ValueError, TypeError, IndexError):
                    failures.append("dense_unavailable")
        if mode == "rerank" and used == "hybrid":
            for client in self.provider.rankers if configured else [self.provider]:
                if not client.key:
                    failures.append("rerank_missing_credentials")
                    continue
                try:
                    scores = client.rerank(query, [h.text[:1600] for h in hits])
                    hits = [Hit(hits[i].id, hits[i].text, score) for i, score in scores]
                    used, rerank_model = "rerank", client.rerank_model if configured else RERANK
                    break
                except (RuntimeError, OSError, ValueError):
                    failures.append("rerank_unavailable")
        return Result(hits[:limit], used, (perf_counter() - start) * 1000, ",".join(failures),
                      embedding_model, rerank_model)
