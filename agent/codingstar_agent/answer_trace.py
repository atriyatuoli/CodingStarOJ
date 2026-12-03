"""Inspect a local teacher problem-generation answer without contacting the provider."""
import argparse
from contextlib import closing
import json
import os
from pathlib import Path
import sqlite3


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("task")
    parser.add_argument("--request", help="include the answer for this modelRequest only")
    parser.add_argument("--directory", default=os.getenv("PROBLEM_ANSWER_LOG_DIR") or "~/.codingstaroj/problem-answers")
    args = parser.parse_args()
    path = Path(args.directory).expanduser().resolve() / "problem-answers.sqlite3"
    if not path.is_file():
        parser.exit(1, "No local answer database found.\n")
    columns = "recorded_at,stage,outcome,model_request,ai_request"
    sql = f"SELECT {columns} FROM answers WHERE task=? ORDER BY rowid"
    values = (args.task,)
    if args.request:
        sql = f"SELECT {columns},content FROM answers WHERE task=? AND model_request=?"
        values += (args.request,)
    try:
        with closing(sqlite3.connect(path.as_uri() + "?mode=ro", uri=True)) as database:
            database.row_factory = sqlite3.Row
            rows = database.execute(sql, values).fetchall()
    except sqlite3.Error as exc:
        parser.exit(1, f"Answer database unavailable ({type(exc).__name__}).\n")
    if not rows:
        parser.exit(1, "No matching retained answer.\n")
    for row in rows:
        print(json.dumps(dict(row), ensure_ascii=False))


if __name__ == "__main__":
    main()
