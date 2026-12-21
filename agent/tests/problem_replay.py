"""Loopback-only real Agent and deterministic provider for integration tests."""
from collections import Counter
from contextlib import contextmanager
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from dataclasses import replace
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from threading import Event, Thread

from codingstar_agent.server import AgentServer
from test_llm_client import settings
from test_problem_generation import (
    chinese_draft_payload,
    evidence_payload,
    independent_payload,
    plan_payload,
    primary_payload,
    review_payload,
    tests_payload,
    validator_payload,
)



@contextmanager
def replay(mode, *, capacity=None, single_reference=False, coach_local_free=False):
    if mode not in {"valid", "duplicate", "unavailable", "timeout_three", "timeout_always",
                    "token_count", "empty", "bad_json", "truncated", "truncated_plan", "review_changes", "review_invalid"}:
        raise ValueError("unknown fixture")
    schemas = {}
    calls = Counter()
    artifacts = {
        "xcpc_problem_draft": chinese_draft_payload(),
        "xcpc_statement_samples": chinese_draft_payload(),
        "xcpc_solution_plan": plan_payload(),
        "xcpc_correctness_evidence": evidence_payload(),
        "xcpc_validator": validator_payload(),
        "xcpc_primary_solutions": primary_payload(),
        "xcpc_independent_solutions": independent_payload(),
        "xcpc_test_plan": tests_payload(),
        "xcpc_review": review_payload(),
        "coach_step": {"focus": "boundary", "line": 1, "candidateInput": None},
    }

    artifacts["xcpc_solution_plan"].update(algorithm="Read and print n.",
        proof="Printing n reproduces the required value.", complexity="O(1) time and space.")
    for role in ("primary", "independent"):
        for solution in artifacts["xcpc_" + role + "_solutions"]["solutions"]:
            if solution["language"] == "CPP17":
                solution["sourceCode"] = (
                    "#include <iostream>\nint main(){int n;std::cin>>n;std::cout<<n<<'\\n';}"
                    if role == "primary" else
                    "#include <cstdio>\nint main(){int n; if(scanf(\"%d\",&n)==1) printf(\"%d\\n\",n);}"
                )
            else:
                solution["sourceCode"] = (
                    "import java.util.Scanner; public class Main {public static void main(String[] a){"
                    "System.out.println(new Scanner(System.in).nextInt());}}"
                    if role == "primary" else
                    "import java.io.*; public class Main {public static void main(String[] a)throws Exception{"
                    "System.out.println(Integer.parseInt(new BufferedReader(new InputStreamReader(System.in)).readLine().trim()));}}"
                )
    artifacts["xcpc_validator"]["sourceCode"] = (
        "#include <iostream>\n#include <string>\nint main(){int n;std::string extra;"
        "return !(std::cin>>n)||n<1||n>100||bool(std::cin>>extra);}"
    )
    if single_reference:
        for stage in ("xcpc_problem_draft", "xcpc_statement_samples"):
            problem = artifacts[stage]["problem"]
            problem["supportedLanguages"] = ["CPP17"]
            problem.pop("sampleInput")
            problem.pop("sampleOutput")
            for sample in problem["samples"]:
                sample.pop("outputData")
        for role in ("primary", "independent"):
            solutions = artifacts["xcpc_" + role + "_solutions"]["solutions"]
            solutions[:] = [s for s in solutions if s["language"] == "CPP17"]
    if mode == "token_count":
        draft = artifacts["xcpc_problem_draft"]
        spec = draft["inputSpec"]
        spec["maxTotalTokens"] = 6
        spec["lines"].append({"repeat": "1", "tokens": spec["lines"][0]["tokens"] * 5})
        problem = draft["problem"]
        problem["sampleInput"] = problem["samples"][0]["inputData"] = "5\n1 2 3 4 5\n"
        problem["samples"][1]["inputData"] = "1\n99\n"
    if mode == "duplicate":
        tests = artifacts["xcpc_test_plan"]["testCases"]
        tests[1]["inputData"] = tests[0]["inputData"]

    release_stalled = Event()

    class Provider(BaseHTTPRequestHandler):
        def log_message(self, *_args) -> None:
            pass

        def do_POST(self) -> None:
            payload = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            contract = payload["response_format"]["json_schema"]
            name = contract["name"]
            calls[name] += 1
            schemas[name] = contract["schema"]
            if name == "xcpc_test_plan" and (mode == "timeout_always" or
                                            mode == "timeout_three" and calls[name] <= 3):
                release_stalled.wait(8)
                return
            if mode == "unavailable" and name == "xcpc_test_plan":
                self.send_error(503)
                return
            content = json.dumps(artifacts[name])
            if name == "xcpc_correctness_evidence" and "invariant" in contract["schema"]["properties"]:
                content = json.dumps({"invariant": "读入后输出值保持为原整数。", "scope": "所有合法输入",
                                      "limitations": ["不验证具体实现。"]})
            if name == "xcpc_review" and mode in ("review_changes", "review_invalid"):
                verdict = review_payload(False, ["TEST_CASES"])
                if mode == "review_invalid":
                    verdict["issues"] = ["private-marker" * 100]
                content = json.dumps(verdict)
            truncated = mode == "truncated" or (mode == "truncated_plan" and name == "xcpc_test_plan")
            if mode in {"empty", "bad_json"} or truncated:
                content = "" if mode == "empty" else '{"private-marker":'
            body = json.dumps({"choices": [{"message": {"content": content},
                                           "finish_reason": "length" if truncated else "stop"}]}).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

    provider = ThreadingHTTPServer(("127.0.0.1", 0), Provider)
    provider_thread = Thread(target=provider.serve_forever, daemon=True)
    provider_thread.start()
    agent = AgentServer(("127.0.0.1", 0), replace(
        settings(),
        agent_api_token="fixture-agent-token",
        coach_local_free=coach_local_free,
        llm_base_url=f"http://127.0.0.1:{provider.server_port}/v1",
        llm_max_response_bytes=1048576,
        llm_problem_stage_timeout_seconds=1 if mode.startswith("timeout_") else 120,
        llm_workflow_max_parallel_stages=1 if mode == "unavailable" else 4,
        llm_workflow_max_rounds=0,
        llm_workflow_max_validation_retries=1,
        llm_max_transport_retries=0,
    ))
    if capacity is not None:
        client = agent.generate.__self__
        client._quota = capacity
        client._sleeper = capacity.wait

    agent_thread = Thread(target=agent.serve_forever, daemon=True)
    agent_thread.start()
    try:
        yield agent.server_port, schemas, calls
    finally:
        release_stalled.set()
        agent.shutdown()
        agent.server_close()
        agent_thread.join(5)
        provider.shutdown()
        provider.server_close()
        provider_thread.join(5)


def run_java_replays():
    import os
    import shutil
    import subprocess
    from contextlib import ExitStack
    with ExitStack() as stack:
        env = os.environ.copy()
        for mode in ("duplicate", "unavailable", "token_count"):
            port, _, _ = stack.enter_context(replay(mode, single_reference=True))
            env["CODINGSTAR_REPLAY_" + mode.upper() + "_PORT"] = str(port)
        selector = "DurableAiTaskHttpTests#realAgentReplayPersistsTeacherDiagnostic"
        if "--sandbox" in sys.argv:
            judge_port = int(env["CODINGSTAR_REPLAY_JUDGE_PORT"])
            if not 1 <= judge_port <= 65535 or not env.get("CODINGSTAR_REPLAY_JUDGE_TOKEN"):
                raise ValueError("private loopback judge and its dedicated token are required")
            env["JUDGE_SERVICE_BASE_URL"] = f"http://127.0.0.1:{judge_port}"
            env["JUDGE_SERVICE_TOKEN"] = env["CODINGSTAR_REPLAY_JUDGE_TOKEN"]
            port, _, _ = stack.enter_context(replay("valid", single_reference=True))
            env["CODINGSTAR_REPLAY_VALID_PORT"] = str(port)
            selector += "+realAgentReplayReachesTeacherReviewWithPrivateSandbox"
        subprocess.run([shutil.which("mvn") or "mvn", "-B", "-pl", "problem-service", "-am",
                        "-Dtest=" + selector,
                        "-Dsurefire.failIfNoSpecifiedTests=false", "test"], check=True, env=env,
                       cwd=Path(__file__).resolve().parents[2] / "back-end/CodingStarOJ")


if __name__ == "__main__":
    run_java_replays()
