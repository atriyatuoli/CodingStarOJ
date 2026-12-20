"""Opt-in M2 acceptance using the isolated test database and a temporary Judge process."""
from contextlib import contextmanager
from pathlib import Path
import os
import secrets
import socket
import subprocess
import time
from urllib.request import urlopen
from uuid import uuid4


@contextmanager
def local_judge():
    root = Path(__file__).resolve().parents[2]
    jar, = (root / "back-end/CodingStarOJ/judge-service/target").glob("judge-service-*.jar")
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    token = secrets.token_hex(32)
    url = f"http://127.0.0.1:{port}"
    env = dict(os.environ, SERVER_ADDRESS="127.0.0.1", SERVER_PORT=str(port), NACOS_ENABLED="false",
               JUDGE_SERVICE_TOKEN=token, JUDGE_DOCKER_RESOURCE_SCOPE="pa-" + uuid4().hex,
               JUDGE_DOCKER_HOST="http://192.168.100.130:2375", JUDGE_DOCKER_ALLOW_INSECURE="true")
    proc = subprocess.Popen(["java", "-jar", str(jar)], env=env, stdout=subprocess.DEVNULL,
                            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    try:
        for _ in range(90):
            if proc.poll() is not None:
                raise RuntimeError("Test Judge stopped before startup")
            try:
                with urlopen(url + "/health", timeout=1):
                    break
            except OSError:
                time.sleep(0.5)
        else:
            raise TimeoutError("Test Judge startup")
        os.environ.update(PROBLEM_JUDGE_URL=url, PROBLEM_JUDGE_SERVICE_TOKEN=token)
        yield
    finally:
        proc.terminate()
        proc.wait(timeout=15)


def main():
    import argparse
    from unittest.mock import patch
    from problem_agent.infrastructure.external import Connections, FunctionModel, Judge
    from problem_agent.loop import AgentLoop
    from problem_agent.runtime import ProblemAgent

    parser = argparse.ArgumentParser()
    parser.add_argument("--repair", action="store_true")
    repair = parser.parse_args().repair
    os.environ["PROBLEM_MYSQL_TEST"] = "1"
    agent = ProblemAgent(owner="9001")
    case = agent.create(uuid4().hex, "C++17 prefix sum of absolute running sums, n <= 200000, abs(x) <= 1000000.")
    tid = case["task_id"]
    print("Test task", tid)
    with local_judge():
        cfg = Connections.load()
        runner = AgentLoop(agent, FunctionModel(cfg), Judge(cfg))
        if repair:
            # Seed a broken candidate and require the real compiler to diagnose it.
            with patch("problem_agent.runtime.SCRIPTED_PRIMARY", "int main(){broken}"):
                agent.write_scripted(tid)
            with patch.object(runner.model, "decide", return_value={
                    "call": {"name": "compile", "arguments": {}}, "tokens": 0}):
                state, _ = runner.reserve(tid, {"max_model_calls": 8, "max_tool_calls": 8,
                                                "max_reported_tokens": 24000})
                runner.settle(tid, state.pending, "MODEL_RESULT", runner.model.decide(state, "", state.pending))
        state = runner.run(tid)
    for item in agent.history(tid):
        print(item["sequence"], item["last_action"], item["candidate"]["phase"])
    print(state["status"], state["budget"])
    if not state["sample_passed"] or state["candidate"]["phase"] != "MODEL":
        raise SystemExit("M2 live acceptance did not pass")
    if repair and not any(e["last_action"] == "COMPILE_ERROR" for e in agent.history(tid)):
        raise SystemExit("Missing compiler diagnosis")


if __name__ == "__main__":
    main()
