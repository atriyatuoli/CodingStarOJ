"""Offline migration. Stop application writers before --apply. Uses MySQL 8 detached XA."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
from urllib.parse import urlsplit
from uuid import uuid4


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--env-file", type=Path, required=True)
    parser.add_argument("--apply", action="store_true")
    parser.add_argument("--checkpoint", type=Path)
    args = parser.parse_args()
    config = {}
    for line in args.env_file.read_text("utf-8-sig").splitlines():
        if "=" in line and not line.lstrip().startswith("#"):
            name, value = line.split("=", 1)
            config[name.strip()] = value.strip().strip('"')
    def execute(owner, sql):
        url = urlsplit(config[owner + "_DB_URL"].removeprefix("jdbc:"))
        command = ["mysql", "--protocol=TCP", "--connect-timeout=5", "--batch", "--skip-column-names",
                   "-h", url.hostname, "-P", str(url.port or 3306), "-u", config[owner + "_DB_USERNAME"],
                   "-D", url.path.lstrip("/")]
        result = subprocess.run(command, input=sql, text=True, encoding="utf8", capture_output=True,
                                env=dict(os.environ, MYSQL_PWD=config[owner + "_DB_PASSWORD"]))
        if result.returncode:
            raise RuntimeError(owner + ": " + result.stderr.strip())
        return result.stdout.splitlines()

    tables = {"PROBLEM": ["oj_ai_test_generation", "oj_ai_problem_generation", "oj_problem"],
              "SUBMISSION": ["oj_submission"]}
    rows = execute("PROBLEM", "SELECT id,problem_key FROM oj_problem ORDER BY id")
    mapping = {}
    for number, row in enumerate(rows, 1):
        ident, old = row.split("\t")
        if not ident.isdecimal() or not re.fullmatch(r"[A-Za-z0-9_-]{1,64}", old) or number > 99999:
            raise ValueError("Unexpected problem identifier or exhausted number space")
        mapping[int(ident)] = (old, f"P{number:05d}")
    if all(re.fullmatch(r"P[0-9]{5}", old) for old, _ in mapping.values()):
        print("All problem identifiers are already numbered.")
        return
    if any(re.fullmatch(r"[pP][0-9]{5}", old) for old, _ in mapping.values()):
        raise ValueError("Mixed numbering requires checking the existing mapping before applying")
    for owner, names in tables.items():
        for table in names:
            if table == "oj_problem":
                continue
            for row in execute(owner, f"SELECT DISTINCT problem_id,problem_key FROM {table} WHERE problem_key IS NOT NULL"):
                ident, key = row.split("\t")
                if not ident.isdecimal() or mapping.get(int(ident), (None,))[0] != key:
                    raise ValueError(f"Unmatched reference in {table}: {ident}")
    print("Planned changes:", json.dumps(mapping))
    if not args.apply:
        return
    if not args.checkpoint:
        parser.error("--apply requires a new private --checkpoint path")
    branches = {owner: "number_" + uuid4().hex for owner in tables}
    with args.checkpoint.open("x", encoding="utf8") as checkpoint:
        json.dump({"mapping": mapping, "xaBranches": branches}, checkpoint)
        checkpoint.flush()
        os.fsync(checkpoint.fileno())
    prepared = []
    try:
        for owner, names in tables.items():
            statements = [f"XA START '{branches[owner]}'"]
            for table in names:
                column = "id" if table == "oj_problem" else "problem_id"
                for ident, (old, new) in mapping.items():
                    statements.append(f"UPDATE {table} SET problem_key='{new}' WHERE {column}={ident} AND BINARY problem_key='{old}'")
            statements += [f"XA END '{branches[owner]}'", f"XA PREPARE '{branches[owner]}'"]
            execute(owner, ";\n".join(statements))
            prepared.append(owner)
    except Exception:
        for owner in prepared:
            execute(owner, f"XA ROLLBACK '{branches[owner]}'")
        raise
    for owner in prepared:
        execute(owner, f"XA COMMIT '{branches[owner]}'")
    actual = execute("PROBLEM", "SELECT id,problem_key FROM oj_problem ORDER BY id")
    if actual != [f"{ident}\t{new}" for ident, (_, new) in mapping.items()]:
        raise RuntimeError("Post-migration verification failed; inspect the checkpoint")
    print("Committed", len(mapping), "problem numbers.")


if __name__ == "__main__":
    main()
