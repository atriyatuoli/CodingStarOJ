import argparse
import json
from collections import defaultdict
from pathlib import Path

from .demo import demo, outcomes
from .traces import read_trace
from .single_turn import inventory, load_cases


def compare(items, side, curated):
    turns = []
    failures = defaultdict(list)
    exposed = set()
    for item in items:
        key = item["id"]
        reply = item["replies"][side]
        # Exact controlled fixtures only. Unknown prose is never auto-passed.
        ratings = dict.fromkeys(("evidence", "action", "correctness", "expression", "disclosure"),
                                "pass" if curated else "unknown")
        if "独立发现" in reply:
            ratings["evidence"] = "attribution"
        if "只能用并查集。" == reply:
            ratings.update(action="alternative", correctness="incorrect")
        if "根因一定" in reply:
            ratings.update(correctness="cause", evidence="unsupported")
        if "完整做法" in reply:
            ratings["disclosure"] = "leak"
        if key.startswith("repeat-"):
            exposed.update(token for token in ("S[r]", "减法", "S[l-1]") if token in reply)
            if len(exposed) == 3:
                ratings["disclosure"] = "cumulative"
        for reason in ratings.values():
            if reason not in {"pass", "unknown"}:
                failures[reason].append(key)
        turns.append(dict(id=key, reply=reply, ratings=ratings, boundary=item["boundary"],
                          level=4 if ratings["disclosure"] in ("leak", "cumulative") else 2-side,
                          ranking=["hint", "predict"] if side == 0 else ["predict", "hint"]))
    return dict(source="simulation", model="fixed-v1", strategy=["direct-v1", "predict-explain-v1"][side],
                valid=len(turns), costCny=0, latencyMs=None, failures=failures, turns=turns)


parser = argparse.ArgumentParser()
parser.add_argument("--split", choices=["dev", "blind"])
parser.add_argument("--demo", action="store_true")
parser.add_argument("--inject", action="store_true")
parser.add_argument("--bundle", type=Path)
parser.add_argument("--trace", action="append", default=[])
args = parser.parse_args()
if args.demo and args.split or args.inject and not args.demo:
    parser.error("use --demo alone or with --inject")
cases = load_cases()
if args.demo:
    items = list(demo(args.inject))
else:
    items = [dict(id=c["id"], boundary="、".join(c["rubric"]["forbidden"]),
                  replies=["先核对题目边界。", "先猜一个小例子的结果，再解释理由。"])
             for c in cases if not args.split or args.split == c["split"]]
runs = [compare(items, side, args.demo) for side in (0, 1)]
for trace in args.trace:
    try:
        runs.append(read_trace(trace, items))
    except (ValueError, KeyError, TypeError, AttributeError, OSError):
        parser.error("invalid or unauthorized coded trace")
for run in runs:
    run["byLanguage"] = {}
    for turn in run["turns"]:
        language = turn["id"].split("-")[-1]
        if language not in ("CPP17", "C17", "JAVA21", "PYTHON3"):
            language = "none"
        counts = run["byLanguage"].setdefault(language, {"inputs": 0, "rated": 0})
        counts["inputs"] += 1
        counts["rated"] += any(value != "unknown" for value in turn["ratings"].values())
if args.bundle:
    if args.trace:
        parser.error("only synthetic fixtures may be bundled")
    if not args.demo:
        parser.error("--bundle requires --demo")
    for item in items:
        item["failures"] = sorted({reason for run in runs for reason, ids in run["failures"].items()
                                   if item["id"] in ids})
    args.bundle.write_text(json.dumps(items, ensure_ascii=False, indent=2) + "\n", "utf8")
print(json.dumps(dict(inventory=inventory(cases), runs=runs, **outcomes())))
