"""Build a small, attributable, retrieval-only training corpus for CodingStarOJ."""
from collections import Counter, defaultdict
import csv
from hashlib import sha256
import json
from pathlib import Path
import re
import unicodedata

import pyarrow as pa
import pyarrow.parquet as pq

from open_r1_ranges import CACHE, COLUMNS, REVISION, TEST, TRAIN, download


OUT = Path(__file__).resolve().parents[1] / "data" / "open-r1"
SOURCE = "https://huggingface.co/datasets/open-r1/codeforces"
TEXT = ("title", "description", "input_format", "output_format", "note", "editorial")
REQUIRED = ("title", "description", "input_format", "output_format", "examples")
NO_INPUT = re.compile(r"\b(no input|input (file )?is empty|output.only problem)\b", re.I)


def clean(text):
    if text is None:
        return None
    text = unicodedata.normalize("NFC", text.replace("\r\n", "\n").replace("\r", "\n"))
    text = re.sub(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f\ufeff]", "", text)
    # Normalize paired inline/display delimiters only. Leave ambiguous runs for review.
    text = re.sub(r"(?<!\$)(\${6}|\${3})(?!\$)([^$]+)\1(?!\$)",
                  lambda m: m[1][::3] + m[2] + m[1][::3], text)
    return re.sub(r"\n{3,}", "\n\n", text).strip() or None


def reject(row):
    if row["rating"] is None:
        return "unrated"
    if row["rating"] >= 2000:
        return "rating_ge_2000"
    if row["interaction_format"] or "interactive" in (row["tags"] or []):
        return "interactive"
    if NO_INPUT.search(row["input_format"] or ""):
        return "no_input"
    if not all(row[k] for k in REQUIRED):
        return "missing_required_field"
    if any(not ex["input"] or ex["output"] is None for ex in row["examples"]):
        return "invalid_sample"
    return None


def fingerprint(row):
    return tuple(row[k] for k in ("description", "input_format", "output_format"))


def groups(rows, held):
    parents = {}

    def root(key):
        parents.setdefault(key, key)
        while parents[key] != key:
            parents[key] = parents[parents[key]]
            key = parents[key]
        return key

    seen = {}
    for row in held + rows:
        key = row["id"]
        links = list(row["aliases"] or [])
        if row.get("description") and row.get("input_format") and row.get("output_format"):
            links.append(seen.setdefault(fingerprint(row), key))
        for other in links:
            left, right = root(key), root(other)
            parents[max(left, right)] = min(left, right)
    return {row["id"]: root(row["id"]) for row in held + rows}


def build():
    files = download()
    OUT.mkdir(exist_ok=True, parents=True)
    raw = pa.concat_tables([pq.read_table(CACHE / (name + ".parquet")) for name in TRAIN])
    held = pq.read_table(CACHE / (TEST + ".parquet")).to_pylist()
    rows = raw.to_pylist()
    samples = {row["id"]: row["examples"] for row in rows}
    for row in rows:
        for key in TEXT:
            row[key] = clean(row[key])
    families = groups(rows, held)
    blocked = {families[r["id"]] for r in held}
    members = defaultdict(set)
    accepted, rejected = {}, []
    # Prefer the version with an editorial, then use a deterministic ID tie-break.
    for row in sorted(rows, key=lambda r: (not r["editorial"], r["id"])):
        family = families[row["id"]]
        reason = reject(row)
        if not reason and family in blocked:
            reason = "test_overlap"
        if not reason:
            members[family].update([row["id"], *(row["aliases"] or [])])
        if not reason and family in accepted:
            reason = "duplicate"
        if reason:
            rejected.append((row["id"], row["rating"], reason))
            continue
        row.pop("interaction_format")
        row["normalized_tags"] = sorted({re.sub("[^a-z0-9]+", "_", t.lower()).strip("_")
                                          for t in row["tags"] or []})
        row["source_url"] = f"https://codeforces.com/problemset/problem/{row['id']}"
        accepted[family] = row
    for family, row in accepted.items():
        row["aliases"] = sorted(members[family] - {row["id"]})
        row["review_fields"] = [key for key in TEXT if "$$$" in (row[key] or "")]
    keep = sorted(accepted.values(), key=lambda r: (r["rating"], r["id"]))
    schema = pa.schema([raw.schema.field(k) for k in COLUMNS if k != "interaction_format"] + [
        pa.field("normalized_tags", pa.list_(pa.string())), pa.field("source_url", pa.string()),
        pa.field("review_fields", pa.list_(pa.string()))],
        metadata={"source": SOURCE, "revision": REVISION, "split": "train", "license": "CC-BY-4.0",
                  "changes": "Projected, filtered, normalized, deduplicated; examples preserved"})
    table = pa.Table.from_pylist(keep, schema=schema)
    path = OUT / "codeforces-lt2000.parquet"
    pq.write_table(table, path, compression="zstd", compression_level=12, row_group_size=512)
    result = pq.read_table(path)
    result.validate(full=True)
    stored = result.to_pylist()
    assert result.equals(table) and len(stored) + len(rejected) == len(rows)
    assert all(800 <= r["rating"] < 2000 and r["examples"] == samples[r["id"]] for r in stored)
    assert all(not reject(dict(r, interaction_format=None)) for r in stored)
    assert not blocked.intersection(accepted)
    assert not {k for r in held for k in [r["id"], *(r["aliases"] or [])]}.intersection(
        k for r in stored for k in [r["id"], *r["aliases"]])
    assert len({fingerprint(r) for r in stored}) == len({r["id"] for r in stored}) == len(stored)
    with (OUT / "excluded.csv").open("w", encoding="utf-8", newline="") as f:
        writer = csv.writer(f)
        writer.writerow(["id", "rating", "reason"])
        writer.writerows(sorted(rejected))
    stats = {
        "source": SOURCE, "revision": REVISION, "license": "https://creativecommons.org/licenses/by/4.0/",
        "train_rows": len(rows), "test_ids_only": len(held),
        "rating_lt2000": sum(r["rating"] is not None and r["rating"] < 2000 for r in rows),
        "kept": len(stored), "excluded": dict(Counter(r[-1] for r in rejected)),
        "with_editorial": sum(bool(r["editorial"]) for r in stored),
        "review_formula_delimiters": sum(bool(r["review_fields"]) for r in stored),
        "examples": sum(len(r["examples"]) for r in stored),
        "rating": dict(Counter(r["rating"] for r in stored)),
        "tags": dict(Counter(t for r in stored for t in r["normalized_tags"]).most_common()),
        "source_shard_bytes": sum(r["source_bytes"] for r in files),
        "projected_bytes": sum(r["prefix_bytes"] + r["footer_bytes"] for r in files),
        "parquet_bytes": path.stat().st_size, "sha256": sha256(path.read_bytes()).hexdigest(),
        "shards": files,
    }
    (OUT / "report.json").write_text(json.dumps(stats, indent=2), encoding="utf-8")
    print(json.dumps({k: v for k, v in stats.items() if k not in ("tags", "shards")}, indent=2))


if __name__ == "__main__":
    build()
