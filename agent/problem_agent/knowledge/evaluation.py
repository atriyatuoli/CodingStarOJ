"""Fixed relevance judgments. No held-out test statements enter retrieval."""
from math import log2, ceil
from .index import DATA, collection
from .provider import EMBED, RERANK, Providers
from .retrieval import Retriever
import json


# Keys are independent of the tag mapping, and include intentional lexical distractors.
QUERIES = [
    ("methods", "带负数的数组怎么切为三个总和相同的非空段", ["split"]),
    ("methods", "求静态数组闭区间和，如何处理左端点为一", ["prefix"]),
    ("methods", "每个位置被若干区间覆盖多少次，交换求和顺序", ["contribution"]),
    ("methods", "非负开销下最长连续区间，滑动窗口", ["window"]),
    ("methods", "怎么证明二分答案的资源可行性单调", ["binary_answer"]),
    ("methods", "如何用并查集合并图的连通分量", ["dsu"]),
    ("methods", "非负图最短路并还原路径", ["shortest"]),
    ("methods", "左右两端取糖果，求和相等的最大数量", ["ends"]),
    ("methods", "prefix sums with equal transformed values and frequency counting", ["equal_prefix"]),
    ("methods", "two pointers matching sorted groups with bounded difference", ["matching"]),
    ("corpus", "书架上按顺序读书，有限时间能连续读多少本", ["279/B"]),
    ("corpus", "给朋友分配金钱，最大化友谊总和并限制贫富差距", ["580/B"]),
    ("corpus", "Kefa counts paths to restaurants avoiding consecutive cats", ["580/C"]),
    ("corpus", "Kefa invite friends money friendship difference", ["580/B"]),
    ("corpus", "partition an array into three nonempty parts with equal sums", ["466/C"]),
    ("corpus", "which pile of worms contains a given label", ["474/B"]),
]


def evaluate(retriever=None):
    retriever = retriever or Retriever.configured()
    provider = retriever.provider
    embed, ranker = EMBED, RERANK
    if isinstance(provider, Providers):
        embed, ranker = provider.embedders[0].embedding_model, provider.rankers[0].rerank_model
    report = {"models": [embed, ranker], "groups": {}}
    for scope in ("methods", "corpus"):
        for mode in ("bm25", "hybrid", "rerank"):
            group = report["groups"][scope + "/" + mode] = {"queries": [], "indices": [collection(scope, False)]}
            if mode != "bm25":
                group["indices"].append(collection(scope, True, embed))
                if not retriever.provider:
                    group["skipped"] = "missing_credentials"
                    continue
            calls, tokens = (provider.calls, provider.tokens) if provider else (0, 0)
            for kind, query, relevant in QUERIES:
                if kind != scope:
                    continue
                result = retriever.search(query, scope=scope, mode=mode, limit=20,
                                          role="explorer" if scope == "methods" else "reviewer")
                keys = [h.id for h in result.hits]
                gain = sum(1 / log2(i + 2) for i, k in enumerate(keys[:5]) if k in relevant)
                ideal = sum(1 / log2(i + 2) for i in range(min(5, len(relevant))))
                group["queries"].append(dict(query=query, relevant=relevant,
                    embedding_model=result.embedding_model, rerank_model=result.rerank_model,
                    scores=[(h.id, h.score) for h in result.hits], actual=result.mode, fallback=result.fallback,
                    ms=round(result.elapsed_ms, 2), recall20=len(set(keys) & set(relevant)) / len(relevant),
                    ndcg5=gain / ideal))
            if provider:
                group.update(calls=provider.calls - calls, tokens=provider.tokens - tokens)
            rows = group["queries"]
            if any(r["actual"] != mode or r["fallback"] for r in rows):
                group["skipped"] = "incomplete_or_degraded"
                continue
            group.update(recall20=sum(r["recall20"] for r in rows)/len(rows),
                         ndcg5=sum(r["ndcg5"] for r in rows)/len(rows),
                         p95_ms=sorted(r["ms"] for r in rows)[ceil(.95*len(rows))-1])
            if mode != "bm25":
                baseline = report["groups"][scope + "/bm25"]["queries"]
                group["deltas"] = {r["query"]: r["ndcg5"] - b["ndcg5"] for r,b in zip(rows,baseline)}
    DATA.mkdir(exist_ok=True, parents=True)
    (DATA / "evaluation.json").write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    for key, group in report["groups"].items():
        print(key, {k:v for k,v in group.items() if k not in ("queries", "deltas", "indices")})
    return report
