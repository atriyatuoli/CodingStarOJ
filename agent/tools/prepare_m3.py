"""Offline Open-R1 preparation. Uses only the local manifest and Parquet files."""
from collections import Counter
from hashlib import sha256
import json
from pathlib import Path
import re

import pyarrow as pa
import pyarrow.parquet as pq

from clean_open_r1 import OUT, clean, fingerprint, groups, reject, TEXT
from open_r1_ranges import REVISION, COLUMNS


def code_only(value):
    # Generated records can contain reasoning traces. Keep just the last completed code block.
    final = value.rpartition("</think>")[2]
    blocks = re.findall(r"```(?:cpp|c\+\+|python|py|python3)?[ \t]*\n(.*?)\n```", final, re.S | re.I)
    return blocks[-1].strip() if blocks else ""


def verify(raw, files):
    if len(files) != 24 or len({(f['repo'], f['path']) for f in files}) != len(files):
        raise ValueError("Expected the 24 pinned Open-R1 shards")
    for f in files:
        path = (raw / f["repo"] / f["path"]).resolve()
        if not path.is_relative_to(raw.resolve()):
            raise ValueError("Invalid shard path")
        with path.open("rb") as stream:
            digest = sha256()
            for chunk in iter(lambda: stream.read(2**20), b""):
                digest.update(chunk)
        if digest.hexdigest() != f["sha256"] or pq.read_metadata(path).num_rows != f["rows"]:
            raise ValueError(f"Invalid shard {path.name}")


def questions(raw, files):
    held, rows = [], []
    for f in files:
        if f["repo"] != "codeforces":
            continue
        assert f["revision"] == REVISION
        target = held if "/test-" in f["path"] else rows
        for row in pq.read_table(raw / f["repo"] / f["path"], columns=COLUMNS).to_pylist():
            for k in TEXT:
                row[k] = clean(row[k])
            target.append(row)
    family = groups(rows, held)
    excluded = {family[r["id"]] for r in held}
    selected, counts, aliases = {}, Counter(), {}
    for r in sorted(rows, key=lambda x: (not x["editorial"], x["id"])):
        key = family[r["id"]]
        reason = reject(r)
        if reason or key in excluded:
            counts[reason or "held_out"] += 1
            continue
        if key in selected:
            counts["duplicate"] += 1
        else:
            selected[key] = r
        for alias in [r["id"], *(r["aliases"] or [])]:
            aliases[alias] = selected[key]["id"]
    assert not set(aliases).intersection(i for r in held for i in [r["id"], *(r["aliases"] or [])])
    assert not set(map(fingerprint, held)).intersection(map(fingerprint, selected.values()))
    return sorted(selected.values(), key=lambda r: r["id"]), aliases, counts


def artifacts(raw, files, ids, out):
    schema = pa.schema([(k, pa.string()) for k in
                        ("id", "kind", "source_shard", "revision", "status", "language", "digest", "code")]
                       + [("row_number", pa.int64())])
    stats, seen, coverage = Counter(), set(), set()
    with pq.ParquetWriter(out, schema, compression="zstd") as writer:
        for f in files:
            if f["repo"] == "codeforces":
                continue
            kind = f["path"].split("/")[0]
            submitted = kind.startswith("selected_")
            columns = (["problem_id", "source", "verdict", "programmingLanguage"] if submitted
                       else ["id", "generation", "finish_reason"])
            shard = f["repo"] + "/" + f["path"]
            pos = 0
            for batch in pq.ParquetFile(raw / shard).iter_batches(128, columns=columns):
                items = []
                for row in batch.to_pylist():
                    pos += 1
                    key = ids.get(row["problem_id" if submitted else "id"])
                    if not key:
                        continue
                    if submitted:
                        source = row["source"]
                        status = row["verdict"]
                        language = row["programmingLanguage"]
                        if (status == "OK") != (kind == "selected_accepted"):
                            continue
                    else:
                        if row["finish_reason"] != "stop":
                            continue
                        source = code_only(row["generation"] or "")
                        status, language = "UNVERIFIED", None
                    if not source or not source.strip():
                        continue
                    digest = sha256(source.encode()).hexdigest()
                    if (key, kind, digest) in seen:
                        continue
                    seen.add((key, kind, digest))
                    stats[kind] += 1
                    coverage.add((key, kind))
                    items.append(dict(id=key, kind=kind, source_shard=shard, revision=f["revision"],
                                      status=status, language=language, digest=digest, code=source, row_number=pos))
                if items:
                    writer.write_table(pa.Table.from_pylist(items, schema=schema))
    return stats, Counter(kind for key, kind in coverage)


def main():
    raw, out = OUT / "raw", OUT / "m3"
    files = json.loads((raw / "manifest.json").read_text())
    verify(raw, files)
    out.mkdir(exist_ok=True)
    rows, ids, excluded = questions(raw, files)
    print("Eligible problems", len(rows), excluded, flush=True)
    path = out / "artifacts.parquet"
    stats, coverage = artifacts(raw, files, ids, path)
    assert sum(stats.values()) == pq.read_metadata(path).num_rows
    with (out / "problems.jsonl").open("w", encoding="utf-8", newline="\n") as target:
        for row in rows:
            data = {k: row[k] for k in ("id", "title", "description", "input_format", "output_format",
                                         "rating", "tags", "editorial", "examples", "note")}
            data.update(revision=REVISION, license="CC-BY-4.0", source="open-r1/codeforces",
                        review_fields=[k for k in TEXT if "$$$" in (row[k] or "")])
            target.write(json.dumps(data, ensure_ascii=False) + "\n")
    report = dict(revision=REVISION, kept=len(rows), excluded=excluded, held_out_overlap=0,
                  artifacts=stats, problems_with_artifact=coverage, files={})
    for file in [out / "problems.jsonl", path]:
        report["files"][file.name] = sha256(file.read_bytes()).hexdigest()
    (out / "stats.json").write_text(json.dumps(report, indent=2, sort_keys=True))
    print(json.dumps(report, indent=2))


if __name__ == "__main__":
    main()
