"""List safe Agent events for one problem task across local process restarts."""
import argparse
import json
import math
from pathlib import Path
import re


_LABELS = {
    "event": (r"agent\.(?:request|stage\.(?:started|completed|failed|reused)|"
              r"model\.(?:attempt|sending|timing|validation|retry_scheduled)|"
              r"answer\.(?:saved|unavailable|write_failed))"),
    "stage": (r"problem_draft|statement_samples|solution_plan|correctness_evidence|validator|"
              r"primary_solutions|independent_solutions|test_plan|review|repair|package"),
    "aiRequest": r"[a-f0-9-]{36}",
    "modelRequest": r"[a-f0-9-]{36}",
    "timestamp": r"[\dT:.+Z-]{10,40}",
    "attempt": r"[0-9]{1,9}",
    "outcome": (r"HTTP_(?:2XX|429|5XX|ERROR)|NETWORK_ERROR|REQUEST_ENCODING_ERROR|"
                r"REQUEST_ERROR|RESPONSE_TOO_LARGE|SCHEMA_ERROR|TIMEOUT|VALIDATED"),
    "rule": (r"TOKEN_COUNT|TOKEN_VALUE|LINE_COUNT|MAX_BYTES|MAX_TOTAL_TOKENS|EMPTY_INPUT|"
             r"INVALID_UTF8|DUPLICATE_INPUT|INVALID_SCHEMA|INVALID_DRAFT_LAYOUT|OUTPUT_TRUNCATED|EMPTY_RESPONSE|"
             r"REVIEW_ISSUE_TOO_LONG|REVIEW_TARGETS_MISSING|REVIEW_CONFLICT|REVIEW_INVALID|"
             r"INVALID_ENVELOPE|INVALID_JSON|MISSING_EXECUTABLE_EVIDENCE|MISSING_REPAIR_INPUT_SPEC"),
    "location": r"(?:problem\.samples|testCases)\[\d+\]\.inputData",
}
_NUMBERS = ("line", "expectedTokens", "actualTokens", "httpStatus", "status", "durationMs",
            "transportMs", "capacityWaitMs", "modelCalls", "retry",
            "promptTokens", "completionTokens", "cachedTokens")


def events(directory: Path, task: str):
    for path in sorted(directory.glob("*.err.log"), key=lambda p: p.stat().st_mtime_ns):
        with path.open(encoding="utf-8-sig", errors="replace") as stream:
            for line in stream:
                if task not in line:
                    continue
                try:
                    row = json.loads(line)
                except (ValueError, RecursionError):
                    continue
                if not isinstance(row, dict) or row.get("task") != task:
                    continue
                result = {key: row[key] for key, pattern in _LABELS.items()
                          if isinstance(row.get(key), str) and re.fullmatch(pattern, row[key])}
                if "event" not in result:
                    continue
                result.update({key: row[key] for key in _NUMBERS if type(row.get(key)) is int})
                cost = row.get("providerCost")
                if type(cost) in (int, float) and 0 <= cost < 1e15 and math.isfinite(cost):
                    result["providerCost"] = cost
                yield {"task": task, **result}


def usage_summary(rows):
    groups = {"total": []}
    for row in rows:
        if row["event"] != "agent.model.timing" or "transportMs" not in row:
            continue
        groups["total"].append(row)
        groups.setdefault(row.get("stage", "unknown"), []).append(row)

    def summarize(calls):
        result = {"calls": len(calls)}
        for key in ("promptTokens", "completionTokens", "providerCost", "transportMs"):
            values = [r[key] for r in calls if key in r and r[key] >= 0]
            result[key] = sum(values) if values else None
            if key != "transportMs":
                result[key + "ReportedCalls"] = len(values)
        measured = [r for r in calls if 0 <= r.get("cachedTokens", -1) <= r.get("promptTokens", -1)]
        tokens = sum(r["promptTokens"] for r in measured)
        cached = sum(r["cachedTokens"] for r in measured)
        result.update(cacheReportedCalls=len(measured), measuredPromptTokens=tokens,
                      cachedTokens=cached if measured else None, missTokens=tokens-cached if measured else None,
                      cacheHitPercent=round(100 * cached / tokens, 2) if tokens else None)
        return result

    return {"total": summarize(groups.pop("total")),
            "byStage": {k: summarize(v) for k, v in groups.items()}}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("task")
    parser.add_argument("--usage", action="store_true", help="Summarize provider usage by stage")
    parser.add_argument("--directory", type=Path,
                        default=Path(__file__).resolve().parents[1] / ".runtime" / "agent-8001")
    args = parser.parse_args()
    if not re.fullmatch(r"apg_[A-Za-z0-9_-]{1,59}", args.task):
        parser.error("Expected an apg_ task identifier")
    found = False
    try:
        rows = events(args.directory, args.task)
        if args.usage:
            matched = list(rows)
            if matched:
                print(json.dumps({"task": args.task, **usage_summary(matched)}))
                return
            parser.exit(1, "No matching Agent events in this directory.\n")
        for row in rows:
            print(json.dumps(row))
            found = True
    except OSError as exc:
        parser.exit(2, f"Cannot read Agent logs ({type(exc).__name__}).\n")
    if not found:
        parser.exit(1, "No matching Agent events in this directory.\n")


if __name__ == "__main__":
    main()
