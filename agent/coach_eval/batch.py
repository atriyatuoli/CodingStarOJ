"""Run only the bundled synthetic cases, then review matched replies offline."""
import argparse
from collections import Counter, defaultdict
import hashlib
import json
import math
from pathlib import Path
import random
import re
import time
from uuid import uuid4

from .single_turn import load_cases
from .traces import RATINGS


PILOT = [f"{family}-{scenario}" for family in ("P01", "P03", "P05") for scenario in "ABC"]
PILOT += ["P09-A-CPP17", "P09-B-PYTHON3", "P09-C-JAVA21"]


def select_cases(split, ids):
    cases = [c for c in load_cases() if c["split"] == split and (not ids or c["id"] in ids)]
    if not cases or ids and len(cases) != len(ids):
        raise ValueError("invalid selection")
    return cases


def _payload(context):
    from codingstar_agent.chat import parse_chat

    history = []
    for entry in context["history"]:
        field = {"user": "question", "assistant": "message"}[entry["role"]]
        history.append({field: entry["content"], "idea": "思路", "goal": "推导", "evidence": "历史"})
    request = dict(statement=context["problem"], question=context["student"], history=history)
    if "code" in context:
        request["sourceCode"] = context["code"]
        request["statement"] += "\n提交语言 " + context["language"]
    return parse_chat(request)


def _runtime(use_model):
    from codingstar_agent.chat import Chat
    from codingstar_agent.config import Settings
    from codingstar_agent.llm_client import LlmClient, free_coach_endpoint, ollama_coach_endpoint

    if not use_model:
        return Chat(None, None), None
    settings = Settings.from_env()
    if (not (free_coach_endpoint(settings) or ollama_coach_endpoint(settings))
            or not re.fullmatch(r"[A-Za-z0-9._:/-]{1,128}", settings.llm_model)):
        raise ValueError("no approved endpoint")
    return Chat(LlmClient(settings), settings), settings.llm_model


def _digest(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True).encode()).hexdigest()


def _stats(turns):
    by_language = defaultdict(Counter)
    for turn in turns:
        parts = turn["id"].split("-")
        by_language[parts[2] if len(parts) == 3 else "none"][turn["status"]] += 1
    timings = sorted(t["latencyMs"] for t in turns)
    return dict(counts=dict(Counter(t["status"] for t in turns)),
                byLanguage={k: dict(v) for k, v in by_language.items()},
                latencyMs=sum(timings), p95Ms=timings[math.ceil(0.95 * len(timings)) - 1])


def evaluate(cases, chat, revision, model):
    turns = []
    for case in cases:
        request = _payload(case["input"])
        start = time.monotonic()
        try:
            result = chat.run(request)
            status = {"本地": "fallback" if model else "local", "模型辅助": "model"}[result["mode"]]
            reply = result["message"]
            if not isinstance(reply, str) or not reply.strip():
                raise ValueError("empty reply")
        except (TimeoutError, OSError, RuntimeError, KeyError, TypeError, ValueError):
            # One failure must not drop the remaining observations or log provider data.
            status, reply = "error", None
        turns.append(dict(id=case["id"], status=status, reply=reply,
                          latencyMs=round((time.monotonic() - start) * 1000)))
    return dict(dataset=_digest(cases), split=cases[0]["split"], revision=revision, model=model,
                costCny=None if model else 0, turns=turns, **_stats(turns))


def _pairs(baseline, candidate):
    ids = [t["id"] for t in baseline["turns"]]
    cases = select_cases(baseline["split"], ids)
    if (baseline["split"] != candidate["split"]
            or _digest(cases) != baseline["dataset"] or baseline["dataset"] != candidate["dataset"]):
        raise ValueError("mismatched evaluation sets")
    for case, old, new in zip(cases, baseline["turns"], candidate["turns"], strict=True):
        if not case["id"] == old["id"] == new["id"]:
            raise ValueError("mismatched ids")
        yield case, old, new


def _blind_sides(seed, key):
    return ("left", "right") if random.Random(seed + key).getrandbits(1) else ("right", "left")


def review_form(baseline, candidate, seed=None):
    seed = seed or uuid4().hex
    order = _digest([baseline, candidate, seed])
    pairs = []
    for case, old, new in _pairs(baseline, candidate):
        if any(row["status"] not in ("local", "model") for row in (old, new)):
            continue
        pair = dict(id=case["id"], input=case["input"], rubric=case["rubric"], choice="unknown")
        for side, row in zip(_blind_sides(order, case["id"]), (old, new)):
            pair[side] = dict(reply=row["reply"], ratings=dict.fromkeys(RATINGS, "unknown"))
        pairs.append(pair)
    return dict(seed=seed, batch=_digest([baseline, candidate]), pairs=pairs)


def _summary(run):
    axes = {axis: dict(measured=0, passed=0, failed=0, unknown=0) for axis in RATINGS}
    return dict(revision=run["revision"], model=run["model"], costCny=run["costCny"],
                axes=axes, failures=defaultdict(list), **_stats(run["turns"]))


def compare(baseline, candidate, form):
    # Only choice and ratings may be edited. Recreate the original blinded form
    # so a review cannot silently be applied to different versions or replies.
    expected = review_form(baseline, candidate, form["seed"])
    order = _digest([baseline, candidate, form["seed"]])
    summaries = {"baseline": _summary(baseline), "candidate": _summary(candidate)}
    choices = Counter()
    for row, template in zip(form["pairs"], expected["pairs"], strict=True):
        sides = dict(zip(_blind_sides(order, row["id"]), summaries))
        choice = row["choice"]
        if choice not in ("left", "right", "tie", "neither", "unknown"):
            raise ValueError("invalid choice")
        choices[sides.get(choice, choice)] += 1
        template["choice"] = choice
        for side, version in sides.items():
            for axis in RATINGS:
                rating = row[side]["ratings"][axis]
                if rating in RATINGS[axis]:
                    summaries[version]["failures"][rating].append(row["id"])
                    metric = "failed"
                elif rating in ("pass", "unknown"):
                    metric = "passed" if rating == "pass" else "unknown"
                else:
                    raise ValueError("invalid rating")
                template[side]["ratings"][axis] = rating
                summaries[version]["axes"][axis][metric] += 1
                summaries[version]["axes"][axis]["measured"] += metric != "unknown"
    if expected != form:
        raise ValueError("review does not match")
    included = {row["id"] for row in form["pairs"]}
    excluded = [dict(id=c["id"], baseline=a["status"], candidate=b["status"])
                for c, a, b in _pairs(baseline, candidate) if c["id"] not in included]
    return dict(split=baseline["split"], paired=len(included), excluded=excluded, choices=choices, **summaries)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="action", required=True)
    run = sub.add_parser("run")
    run.add_argument("--revision", required=True)
    run.add_argument("--split", choices=("dev", "blind"), default="dev")
    run.add_argument("--allow-blind", action="store_true")
    selection = run.add_mutually_exclusive_group()
    selection.add_argument("--case", dest="ids", action="append")
    selection.add_argument("--pilot", dest="ids", action="store_const", const=PILOT,
                           help="twelve development inputs covering four teaching goals")
    run.add_argument("--use-model", action="store_true", help="opt in to the configured coach provider")
    pair, report = sub.add_parser("pair"), sub.add_parser("report")
    for command in (pair, report):
        command.add_argument("baseline", type=Path)
        command.add_argument("candidate", type=Path)
    report.add_argument("review", type=Path)
    for command in (run, pair, report):
        command.add_argument("--out", type=Path, help="write a new UTF-8 JSON file instead of stdout")
    args = parser.parse_args()
    if args.action == "run" and args.split == "blind" and not args.allow_blind:
        parser.error("blind cases require --allow-blind")
    try:
        if args.out:
            if args.out.exists():
                parser.error("output already exists")
            args.out.parent.mkdir(parents=True, exist_ok=True)
        if args.action == "run":
            if not re.fullmatch(r"[A-Za-z0-9._-]{1,64}", args.revision):
                parser.error("invalid revision")
            cases = select_cases(args.split, args.ids)
            chat, model = _runtime(args.use_model)
            data = evaluate(cases, chat, args.revision, model)
        else:
            baseline, candidate = [json.loads(path.read_bytes()) for path in (args.baseline, args.candidate)]
            if args.action == "pair":
                data = review_form(baseline, candidate)
            else:
                data = compare(baseline, candidate, json.loads(args.review.read_bytes()))
        if args.out:
            with args.out.open("x", encoding="utf8") as file:
                json.dump(data, file, ensure_ascii=False, indent=2)
        else:
            print(json.dumps(data))
    except (TypeError, ValueError, KeyError, OSError, AttributeError):
        parser.error("invalid case selection, coach configuration, batch file or review")
    if args.action == "run" and any(data["counts"].get(state, 0) for state in ("fallback", "error")):
        return 3
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
