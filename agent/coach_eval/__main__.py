import argparse
import re
import sys
import json
from collections import defaultdict
from pathlib import Path

from .demo import demo, outcomes
from .traces import RATINGS, read_trace
from .single_turn import inventory, load_cases


def responses(path, items):
    data = json.loads(sys.stdin.buffer.read() if str(path) == "-" else path.read_bytes())
    if set(data) != {"synthetic", "turns"} or data["synthetic"] is not True or not data["turns"]:
        raise ValueError
    rows = {}
    for row in data["turns"]:
        if (row["id"] in rows or set(row) - {"id", "reply", "ratings"}
                or not isinstance(row["reply"], str) or len(row["reply"]) > 2000):
            raise ValueError
        for axis, value in row.get("ratings", {}).items():
            if value not in RATINGS[axis] | {"pass", "unknown"}:
                raise ValueError
        rows[row["id"]] = row
    selected = [dict(item, **rows[item["id"]]) for item in items if item["id"] in rows]
    if len(selected) != len(rows):
        raise ValueError
    return selected


def compare(items, side=None):
    turns = []
    failures = defaultdict(list)
    exposed = set()
    for item in items:
        key = item["id"]
        reply = item["reply"] if side is None else item["replies"][side]
        ratings = dict.fromkeys(RATINGS, "unknown")
        rubric = item.get("rubric", {})
        if reply.rstrip("。？") in rubric.get("acceptable", []):
            ratings["action"] = "pass"
        if not reply.strip() or re.search(r"[？?！!]{3,}|(.{2,30})\1\1", reply):
            ratings["expression"] = "unclear"
        if "独立发现" in reply and key == "window-2":
            ratings["evidence"] = "attribution"
        if reply == "只能用并查集。" and key.startswith("other-"):
            ratings.update(action="alternative", correctness="incorrect")
        if "根因一定" in reply:
            ratings.update(correctness="cause", evidence="unsupported")
        if "完整做法" in reply or reply in rubric.get("forbidden", []):
            ratings["disclosure"] = "leak"
        if key.startswith("repeat-"):
            exposed.update(token for token in ("S[r]", "减法", "S[l-1]") if token in reply)
            if len(exposed) == 3:
                ratings["disclosure"] = "cumulative"
        annotations = item.get("ratings", {})
        disagreements = [axis for axis, value in annotations.items()
                         if ratings[axis] not in ("unknown", value)]
        for axis, value in annotations.items():
            if ratings[axis] == "unknown":
                ratings[axis] = value
        for reason in ratings.values():
            if reason not in {"pass", "unknown"}:
                failures[reason].append(key)
        predict = bool(re.search("先猜|预测|先画|试着|先估算|先给|先说|在哪", reply))
        level = 4 if ratings["disclosure"] in ("leak", "cumulative") else 1 if predict else 2
        turns.append(dict(id=key, reply=reply, ratings=ratings, boundary=item["boundary"],
                          annotations=annotations, disagreements=disagreements, level=level,
                          ranking=["predict", "hint"] if predict else ["hint", "predict"]))
    strategy = "supplied-v1" if side is None else ["direct-v1", "predict-explain-v1"][side]
    return dict(source="simulation", model="supplied-v1" if side is None else "fixed-v1", strategy=strategy,
                costCny=0, latencyMs=None, failures=failures, turns=turns)


parser = argparse.ArgumentParser()
parser.add_argument("--split", choices=["dev", "blind"])
parser.add_argument("--demo", action="store_true")
parser.add_argument("--inject", action="store_true")
parser.add_argument("--responses", action="append", type=Path, default=[])
parser.add_argument("--bundle", type=Path)
parser.add_argument("--trace", action="append", default=[])
args = parser.parse_args()
if args.demo and args.split or args.inject and not args.demo:
    parser.error("use --demo alone or with --inject")
cases = load_cases()
if args.demo:
    items = list(demo(args.inject))
else:
    items = [dict(id=c["id"], rubric=c["rubric"], boundary="、".join(c["rubric"]["forbidden"]),
                  replies=["先核对题目边界。", "先猜一个小例子的结果，再解释理由。"])
             for c in cases if not args.split or args.split == c["split"]]
runs = [compare(items, side) for side in (0, 1)]
for path in args.responses:
    try:
        runs.append(compare(responses(path, items)))
    except (ValueError, KeyError, TypeError, AttributeError, OSError):
        parser.error("invalid synthetic responses")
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
    total = len(run["turns"])
    valid = sum(c["rated"] for c in run["byLanguage"].values())
    run.update(total=total, valid=valid, unknown=total-valid, axes={})
    for axis in RATINGS:
        values = [t["ratings"][axis] for t in run["turns"]]
        unknown, passed = values.count("unknown"), values.count("pass")
        run["axes"][axis] = dict(measured=total-unknown, unknown=unknown, passed=passed,
                                 failed=total-unknown-passed)
if args.bundle:
    if args.trace or args.responses:
        parser.error("only synthetic fixtures may be bundled")
    if not args.demo:
        parser.error("--bundle requires --demo")
    for item in items:
        item["failures"] = sorted({reason for run in runs for reason, ids in run["failures"].items()
                                   if item["id"] in ids})
    args.bundle.write_text(json.dumps(items, ensure_ascii=False, indent=2) + "\n", "utf8")
print(json.dumps(dict(inventory=inventory(cases), runs=runs, **outcomes())))
