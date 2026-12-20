"""Read only the Codeforces columns used by the problem agent. No full-download fallback."""
from concurrent.futures import ThreadPoolExecutor
from hashlib import sha256
import io
import json
from pathlib import Path
import re
import time

import pyarrow.parquet as pq
import requests


REVISION = "fbe3f6e903ee854eec2e69e9d96d0306cde59baf"
BASE = f"https://huggingface.co/datasets/open-r1/codeforces/resolve/{REVISION}/data"
ROOT = Path(__file__).resolve().parents[2] / ".runtime" / "open-r1" / REVISION
CACHE = ROOT / "columns"
TRAIN = [f"train-{i:05}-of-00011" for i in range(11)]
TEST = "test-00000-of-00001"
COLUMNS = ("id aliases contest_id contest_name contest_type contest_start contest_start_year index "
           "time_limit memory_limit title description input_format output_format interaction_format "
           "note examples editorial rating tags").split()


def partial(url, byte_range):
    for attempt in range(4):
        try:
            with requests.get(url, headers={"Range": f"bytes={byte_range}", "Accept-Encoding": "identity"},
                              timeout=(10, 45), stream=True) as response:
                # Check before reading any response body, including if a mirror ignores Range.
                match = re.fullmatch(r"bytes (\d+)-(\d+)/(\d+)", response.headers.get("Content-Range", ""))
                if response.status_code != 206 or not match:
                    raise ValueError(f"Range required, received HTTP {response.status_code}")
                start, end, size = map(int, match.groups())
                expected = (f"{max(0, size-65536)}-{size-1}" if byte_range == "-65536" else byte_range)
                if f"{start}-{end}" != expected or end >= size or end - start >= 8 * 1024**2:
                    raise ValueError("Unexpected byte interval")
                data = response.raw.read(end - start + 1)
                if len(data) != end - start + 1:
                    raise ValueError("Incomplete range")
                return data, size
        except (requests.RequestException, OSError, ValueError) as error:
            if attempt == 3:
                raise RuntimeError(f"{url.split('/')[-1]}: {type(error).__name__} {byte_range}") from None
            time.sleep(2 ** attempt)


def fetch(name):
    path = CACHE / (name + ".parquet")
    manifest = path.with_suffix(".json")
    if manifest.exists() and path.exists():
        saved = json.loads(manifest.read_text())
        if saved["sha256"] == sha256(path.read_bytes()).hexdigest():
            return saved
    url = f"{BASE}/{name}.parquet"
    footer, size = partial(url, "-65536")
    metadata = pq.read_metadata(io.BytesIO(footer))
    wanted = ["id", "aliases"] if name == TEST else COLUMNS
    if metadata.num_row_groups != 1 or metadata.schema.to_arrow_schema().names[:len(wanted)] != wanted:
        raise ValueError("Unexpected schema or row groups; refusing full download")
    group = metadata.row_group(0)
    columns = [group.column(i) for i in range(group.num_columns)]
    end = max((c.dictionary_page_offset or c.data_page_offset) + c.total_compressed_size
              for c in columns if c.path_in_schema.split(".")[0] in wanted)
    if end > 8 * 1024**2:
        raise ValueError("Refusing oversized range")
    prefix, total = partial(url, f"0-{end-1}")
    if total != size or prefix[:4] != b"PAR1":
        raise ValueError("Mismatched Parquet ranges")
    table = pq.ParquetFile(io.BytesIO(prefix), metadata=metadata).read(columns=wanted)
    if table.num_rows != metadata.num_rows or table.column_names != wanted:
        raise ValueError("Incomplete projection")
    table.validate(full=True)
    pq.write_table(table, path, compression="zstd")
    record = dict(name=name, rows=table.num_rows, source_bytes=size, prefix_bytes=end,
                  footer_bytes=len(footer), sha256=sha256(path.read_bytes()).hexdigest())
    manifest.write_text(json.dumps(record, indent=2))
    print(name, table.num_rows, end, flush=True)
    return record


def download():
    CACHE.mkdir(parents=True, exist_ok=True)
    with ThreadPoolExecutor(max_workers=4) as workers:
        return list(workers.map(fetch, TRAIN + [TEST]))


if __name__ == "__main__":
    print(sum(r["prefix_bytes"] + r["footer_bytes"] for r in download()), "projected bytes")
