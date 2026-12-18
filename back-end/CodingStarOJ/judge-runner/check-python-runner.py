"""Exercise the deployed Python judge image with the real sandbox supervisor."""

import json
import subprocess
import sys


IMAGE = "codingstaroj/judge-runner:case-reuse-v1"
COMMAND = """set -eu
cd /work
cat > main.py
printf '2 3\n' > input.txt
exec codingstar-sandbox --time-ms 2000 --memory-kb 262144 --output-bytes 65536 \
    --processes 16 --uid 10002 --gid 10002 --input /work/input.txt \
    -- /usr/bin/python3 -I -B /work/main.py
"""


def run(image: str, source: str, expected_output: str) -> int:
    completed = subprocess.run(
        ["docker", "run", "--rm", "-i", "--network", "none", image, "sh", "-c", COMMAND],
        input=source.encode(),
        capture_output=True,
        check=False,
    )
    diagnostics = completed.stderr.decode()
    marker = "__CODINGSTAR_RESULT__"
    if completed.returncode or marker not in diagnostics:
        raise RuntimeError(diagnostics or f"docker exited with {completed.returncode}")
    result = json.loads(diagnostics.rsplit(marker, 1)[1])
    output = completed.stdout.decode().strip()
    print(f"stdout={output!r} metrics={json.dumps(result)}")
    if (output != expected_output or result["exitCode"] or result["signal"]
            or result["timedOut"] or result["outputExceeded"]):
        raise RuntimeError("Sandbox result differs from the expected successful execution")
    return result["cpuUs"]


if __name__ == "__main__":
    image = sys.argv[1] if len(sys.argv) > 1 else IMAGE
    samples = [run(image, "pass\n", "") for _ in range(3)]
    student = run(image, "print(sum(map(int, input().split())))\n", "5")
    print(f"passCpuUs={samples} baselineCpuUs={max(samples)} studentCpuUs={student}")
