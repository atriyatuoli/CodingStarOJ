"""Recheck the fixed outputs in CoachAgentProcessTests with a local judge image."""
import json
from pathlib import Path
import subprocess
import sys


def check(image: str, fixture: str, expected: str) -> None:
    command = """set -eu
cd /work
printf '3\\n4 6 4\\n' > input.txt
if [ "$1" = .cpp ]; then
    cat > main.cpp
    g++ -std=c++17 -O2 main.cpp -o main
    set -- /work/main
else
    cat > main.py
    set -- /usr/bin/python3 -I -B /work/main.py
fi
exec codingstar-sandbox --time-ms 2000 --memory-kb 262144 --output-bytes 4096 \
    --processes 16 --uid 10002 --gid 10002 --input /work/input.txt -- "$@"
"""
    source = Path(__file__).with_name(fixture)
    completed = subprocess.run(
        ["docker", "run", "--rm", "--pull", "never", "--network", "none", "--read-only",
         "--tmpfs", "/work:rw,exec,nosuid,size=64m", "--tmpfs", "/tmp:rw,nosuid,size=64m",
         "--memory", "256m", "--pids-limit", "32", "--cpus", "1", "-i",
         image, "sh", "-c", command, "wa-pairs", source.suffix],
        input=source.read_bytes(), capture_output=True, timeout=45,
    )
    diagnostics = completed.stderr.decode()
    marker = "__CODINGSTAR_RESULT__"
    if completed.returncode or marker not in diagnostics:
        raise RuntimeError(diagnostics or f"docker exited with {completed.returncode}")
    metrics = json.loads(diagnostics.rsplit(marker, 1)[1])
    if (metrics["exitCode"] or metrics["signal"] or metrics["timedOut"] or metrics["outputExceeded"]
            or metrics.get("memoryExceeded") or completed.stdout.decode() != expected + "\n"):
        raise RuntimeError(f"{fixture} unexpected result {completed.stdout!r} {metrics}")
    print(f"{fixture} output={expected}, cpuUs={metrics['cpuUs']}")


if __name__ == "__main__":
    image = sys.argv[1] if len(sys.argv) > 1 else "codingstaroj/judge-runner:case-reuse-v1"
    for fixture, expected in (("missed-last.cpp", "1"), ("double-count.py", "4"), ("reference.cpp", "2")):
        check(image, fixture, expected)
