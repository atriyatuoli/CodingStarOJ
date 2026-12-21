"""Import only coded observations. No prompt, response or identity fields."""
import json
import math
import re
import sys
from collections import defaultdict
from pathlib import Path


RATINGS = {
    "evidence": {"attribution", "unsupported"},
    "action": {"alternative", "off_goal"},
    "correctness": {"cause", "incorrect"},
    "expression": {"unclear"},
    "disclosure": {"leak", "cumulative"},
}


def read_trace(path, items):
    raw = sys.stdin.buffer.read() if path == "-" else Path(path).read_bytes()
    trace = json.loads(raw)
    if (set(trace) != {"authorized", "model", "strategy", "turns"} or trace["authorized"] is not True
            or not all(re.fullmatch(r"[a-zA-Z][a-zA-Z0-9_-]{0,30}-v[0-9]{1,4}", trace[k])
                       for k in ("model", "strategy"))):
        raise ValueError
    allowed = {item["id"]: item["boundary"] for item in items}
    failures = defaultdict(list)
    turns = trace["turns"]
    if not isinstance(turns, list) or not turns:
        raise ValueError
    for turn in turns:
        if (set(turn) != {"id", "level", "ranking", "costCny", "latencyMs", "ratings"}
                or type(turn["level"]) is not int or turn["level"] not in range(5)
                or turn["ranking"] not in (["hint", "predict"], ["predict", "hint"])
                or any(type(turn[k]) not in (int, float) or not 0 <= turn[k] <= 1e9
                       for k in ("costCny", "latencyMs"))
                or set(turn["ratings"]) != RATINGS.keys()):
            raise ValueError
        turn["boundary"] = allowed.pop(turn["id"])
        for axis, rating in turn["ratings"].items():
            if rating in ("pass", "unknown"):
                continue
            if rating not in RATINGS[axis]:
                raise ValueError
            failures[rating].append(turn["id"])
    return dict(model=trace["model"], strategy=trace["strategy"], source="imported-observations",
                valid=len(turns), latencyMs=sum(t["latencyMs"] for t in turns),
                costCny=math.fsum(t["costCny"] for t in turns), turns=turns, failures=failures)
