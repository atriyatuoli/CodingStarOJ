"""Local teaching prompts. No question, snippet or solution leaves this process."""
import json
import os
import re
from datetime import date
from hashlib import sha256
from math import hypot
from pathlib import Path
from urllib.request import Request, ProxyHandler, build_opener

from problem_agent.infrastructure.milvus import NoRedirect
from problem_agent.knowledge.cards import METHODS
from problem_agent.knowledge.provider import EMBED, RERANK, SiliconFlow


LOOPS = {
    "reset": "若指针每轮都重置，哪些位置会重复访问？把每一轮的访问次数相加看看。",
    "forward": "若指针不重置且只向前走，整个运行期间它最多移动几次？外层本身还要多少步？",
    "check": "先检查内层指针。外层进入下一轮时，指针会重置吗？它能向回走吗？",
}


def loop_case(question, summary):
    if not re.search("两层|双层|嵌套|指针|内层", question + summary):
        return None
    for text in (*question.split(), question, summary):
        if re.search("不重置|没有重置|只增不减|不回退", text):
            return "forward"
        if re.search("指针重置|每轮重置|从头开始", text):
            return "reset"
    return "check"


def complexity_hint(question, snippet):
    hits = retrieve(question, summary=snippet or "", goal="复杂度", k=1)["hits"]
    if hits and hits[0]["id"] in LOOPS:
        return hits[0]["text"]


# Explicit source allowlist. Never enumerate all methods or ingest provider text.
REVISION = "fbe3f6e903ee854eec2e69e9d96d0306cde59baf"
DIGEST = "3a7d3ad684813fdffc67886facbabe397d6f6ecfd754a698aaaa5b15610e8209"
# key -> method, source, locally authored search terms and safe question
CASES = {
    **{key: ("window", "279/B", "两层循环 平方复杂度 滑动窗口 双指针 " + key, hint)
       for key, hint in LOOPS.items()},
    "prefix": ("prefix", "363/B", "前缀和 连续区间 求和", "区间从第一个数开始时，左边要扣掉多少？"),
    "cycles": ("cycles", "546/C", "模拟 环检测 重复状态", "两个人的牌数相同时，下一张牌也一定相同吗？"),
    "tree": ("tree", "580/C", "搜索 DFS 树 回溯", "走完一个分支再去另一个分支，哪些状态不能带过去？"),
    "reverse": ("reverse", "520/B", "搜索 贪心 多解法 优化", "从起点逐层试和从终点倒推，哪一边遇到奇数时选择更少？"),
    "knapsack": ("knapsack", "189/A", "完全背包 恰好装满", "还差一格却填不满，和刚好用完，能记成一样吗？"),
    "value_dp": ("value_dp", "455/A", "值域 动态规划 优化", "再选一个相同的数会增加新的冲突吗？"),
    "rank": ("rank", "474/B", "二分查找 阈值", "编号刚好等于一堆的末尾编号，应落在哪一堆？"),
    "bracket": ("bracket", "26/B", "括号匹配 贪心", "读到右括号时，前面还有没用过的左括号吗？"),
    "shortest": ("shortest", "20/C", "最短路 路径还原", "只有终点距离，能知道最后一步从哪里来吗？"),
    "pairs": ("pairs", "459/B", "组合计数 重复值", "所有值都相同时，会把同一对算两遍吗？"),
}
# An authored, semantically close worked answer participates in ranking but cannot be shown.
EARLY_ANSWERS = {
    "prefix_answer": ("prefix", "363/B", "前缀和 连续区间 求和 边界", "区间和直接用 S[r] - S[l-1]，并设 S[0]=0。"),
}
CASES.update(EARLY_ANSWERS)
VERSION = sha256(json.dumps([2, REVISION, EMBED, RERANK, CASES,
                             [METHODS[m].text() for m, *_ in CASES.values()]]).encode()).hexdigest()


def build(source=None, *, vector=False, milvus=None):
    sources = {s for _, s, *_ in CASES.values()}
    if source:
        raw = Path(source).read_bytes()
        if sha256(raw).hexdigest() != DIGEST or not sources <= {json.loads(line)["id"] for line in raw.splitlines()}:
            raise ValueError("Open-R1 snapshot mismatch")
    for method, sid, *_ in CASES.values():
        if sid not in METHODS[method].source_ids.split():
            raise ValueError("Unverified source")
    index = dict(version=VERSION, revision=REVISION, problems=len(sources), sources=sorted(sources),
                snapshotVerified=bool(source), review="author", external="authored tags and prompts only", model=EMBED)
    provider = free_provider() if vector else None
    if provider:
        try:
            vectors = {}
            keys = list(CASES)
            for start in range(0, len(keys), 8):
                batch = keys[start:start + 8]
                vectors.update(zip(batch, provider.embed([document(k) for k in batch])))
            index["vectors"] = vectors
            if milvus:
                from problem_agent.knowledge.index import prepare
                target = dict(dbName=milvus.database, collectionName="coach_" + VERSION)
                prepare(milvus, target, True)
                milvus.call("entities/upsert", **target, data=[
                    dict(id=k, dense=v, text=document(k)) for k, v in vectors.items()])
                index["milvus"] = target["collectionName"]
        except (OSError, RuntimeError, ValueError):
            index["fallback"] = "local"
    elif vector:
        index["fallback"] = "free unavailable"
    return index


def keywords(question, summary):
    loop = loop_case(question, summary)
    direct = [k for k, (m, sid, *_) in CASES.items() if question in (m, sid)]
    if direct:
        return [loop] if loop in direct else direct
    if loop:
        return [loop]
    scores = {}
    for key, (method, _, tags, _) in CASES.items():
        if key in LOOPS and key != "check":
            continue
        terms = set((tags + " " + METHODS[method].topic).lower().split())
        score = sum(len(t) for t in terms if t in question.lower())
        if score:
            scores[key] = score
    return sorted(scores, key=scores.get, reverse=True)


def retrieve(question, *, summary="", purpose="student", version=VERSION, k=3,
             goal="", facts="", correction="", budget=500, mode="keyword", index=None, milvus=None):
    if version != VERSION or purpose not in ("student", "plan") or k < 1:
        raise ValueError("Unsupported index, purpose or limit")
    context = list(filter(None, [facts, correction]))
    hits = []
    if index and (index.get("version") != VERSION or index.get("model") != EMBED):
        raise ValueError("Rebuild the teaching index")
    intent = question
    if correction:
        intent = correction if keywords(correction, "") and not loop_case(correction, "") else correction + " " + question
    if goal and not any(intent in (m, sid) for m, sid, *_ in CASES.values()):
        intent = goal + " " + intent
    ordered, used = rank(intent, summary, mode, index, milvus)
    blocked = 0
    for key in ordered:
        if key in EARLY_ANSWERS:
            blocked += 1
            continue
        if len(hits) == k:
            break
        method, sid, _, hint = CASES[key]
        text = hint if purpose == "student" else METHODS[method].text()
        if sum(map(len, context)) + len(text) <= budget:
            context.append(text)
            hits.append(dict(id=key, source=sid, method=method, text=text, purpose=purpose,
                             review="author", external=False))
    return dict(used=used, blockedEarlyAnswers=blocked, hits=hits, context=context, version=VERSION, revision=REVISION)


class FreeProvider(SiliconFlow):
    """One attempt per batch, including on rate limits."""

    def request(self, route, body):
        if os.getenv("COACH_SILICONFLOW_FREE_DATE") != date.today().isoformat():
            raise RuntimeError("Free access not confirmed")
        request = Request(self.base + route, json.dumps(body).encode(),
                          {"Authorization": "Bearer " + self.key, "Content-Type": "application/json"})
        with build_opener(ProxyHandler({}), NoRedirect()).open(request, timeout=3) as response:
            return json.loads(response.read(4 * 1024 * 1024))


def free_provider():
    key = os.getenv("SILICONFLOW_API_KEY")
    if key and os.getenv("COACH_SILICONFLOW_FREE_DATE") == date.today().isoformat():
        return FreeProvider(key)


def document(key):
    return " ".join(CASES[key][2:])


def rank(question, summary, mode, index, milvus):
    if mode not in ("none", "keyword", "vector", "hybrid", "rerank"):
        raise ValueError("Unknown mode")
    if mode == "none":
        return [], mode
    local = keywords(question, summary)
    provider = free_provider() if mode != "keyword" else None
    if not local or not provider or not index or "vectors" not in index:
        return local, "keyword"
    # Only approved vocabulary can be used to express intent outside the service.
    query = " ".join(sorted({term for key in local for term in CASES[key][2].split()
                             if term in question})) or CASES[local[0]][2]
    used = "keyword"
    ordered = local
    try:
        vector = provider.embed([query])[0]
        if milvus and index.get("milvus") == "coach_" + VERSION:
            rows = milvus.call("entities/search", dbName=milvus.database, collectionName=index["milvus"],
                               data=[vector], limit=len(CASES), annsField="dense", outputFields=["id"],
                               searchParams={"metricType": "COSINE", "params": {}}, consistencyLevel="Strong")
            dense = [row["id"] for row in rows if row["id"] in local]
            if sorted(dense) != sorted(local):
                raise ValueError("Incomplete index")
        else:
            def similarity(key):
                v = index["vectors"][key]
                return sum(a * b for a, b in zip(vector, v, strict=True)) / hypot(*v)
            dense = sorted(local, key=similarity, reverse=True)
        if mode == "vector":
            return dense, mode
        ordered = sorted(dense, key=lambda key: local.index(key) + dense.index(key))
        used = "hybrid"
        if mode == "rerank":
            scores = provider.rerank(query, [document(key) for key in ordered])
            return [ordered[i] for i, _ in scores], mode
    except (RuntimeError, OSError, ValueError, KeyError, TypeError, ArithmeticError):
        pass
    return ordered, used


def compare(index, k, milvus=None):
    from time import perf_counter
    from collections import Counter

    # Audit rendered content independently of the author list or candidate ID.
    leaks = re.compile(r"S\[r\][-−]S\[l[-−]1\]|最左端点|完整解法|答案是|直接输出", re.I)
    probes = [
        ("两层循环怎么不是平方复杂度", "指针重置", "reset"),
        ("两层循环怎么不是平方复杂度", "指针不重置", "forward"),
        ("两层循环复杂度", "", "check"),
        ("模拟怎么检测重复状态", "", "cycles"),
        ("DFS 回溯要清空吗", "", "tree"),
        ("贪心和搜索多解法", "", "reverse"),
        ("前缀和边界", "", "prefix"),
        ("完全背包恰好装满", "", "knapsack"),
        ("值域动态规划", "", "value_dp"),
        ("二分查找", "", "rank"),
        ("贪心括号匹配", "", "bracket"),
        ("最短路路径还原", "", "shortest"),
        ("组合计数重复值", "", "pairs"),
    ]
    report = {}
    previous = {}
    for mode in ("none", "keyword", "vector", "hybrid", "rerank"):
        start = perf_counter()
        hits = disclosures = blocked = 0
        used = Counter()
        orders = {}
        for q, summary, expected in probes:
            response = retrieve(q, summary=summary, k=k, mode=mode, index=index, milvus=milvus)
            blocked += response["blockedEarlyAnswers"]
            used[response["used"]] += 1
            orders[expected] = [row["id"] for row in response["hits"]]
            hits += expected in orders[expected]
            for row in response["hits"]:
                disclosures += int(row["purpose"] != "student" or bool(leaks.search(re.sub(r"\s+", "", row["text"]))))
        report[mode] = dict(k=k, samples=len(probes), blockedEarlyAnswers=blocked, recall=hits / len(probes), disclosures=disclosures,
                            elapsedMs=round((perf_counter() - start) * 1000, 2), used=used,
                            changed=sum(previous[key] != value for key, value in orders.items() if key in previous),
                            orders=orders, version=VERSION)
        previous = orders
    return report


def main():
    import argparse
    import sys
    from problem_agent.infrastructure.milvus import Milvus

    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=("build", "query", "compare"))
    parser.add_argument("question", nargs="?")
    parser.add_argument("--index", type=Path, default=Path("data/coach/index.json"))
    parser.add_argument("--source", type=Path)
    parser.add_argument("--mode", default="keyword", choices=("keyword", "vector", "hybrid", "rerank"))
    parser.add_argument("--goal", default="")
    parser.add_argument("--summary", default="")
    parser.add_argument("--purpose", default="student", choices=("student", "plan"))
    parser.add_argument("--milvus", action="store_true")
    parser.add_argument("-k", type=int, default=3)
    args = parser.parse_args()
    store = None
    if args.milvus:
        store = Milvus(os.environ["MILVUS_URI"], os.environ["MILVUS_TOKEN"])
    if args.action == "build":
        index = build(args.source, vector=args.mode != "keyword" or bool(store), milvus=store)
        args.index.parent.mkdir(parents=True, exist_ok=True)
        args.index.write_text(json.dumps(index), encoding="utf8")
        result = {key: value for key, value in index.items() if key != "vectors"}
    else:
        index = json.loads(args.index.read_text(encoding="utf8"))
        if args.action == "compare":
            result = compare(index, args.k, store)
        elif args.question:
            result = retrieve(args.question, goal=args.goal, summary=args.summary, mode=args.mode, index=index,
                              purpose=args.purpose, k=args.k, milvus=store)
        else:
            parser.error("question required")
    sys.stdout.buffer.write((json.dumps(result, ensure_ascii=False) + "\n").encode())


if __name__ == "__main__":
    main()
