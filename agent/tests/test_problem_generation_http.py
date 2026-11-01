from __future__ import annotations

from dataclasses import replace
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from threading import Thread
import unittest
from urllib import request

from codingstar_agent.server import AgentServer
from test_llm_client import settings
from test_problem_generation import (
    draft_payload,
    evidence_payload,
    independent_payload,
    plan_payload,
    primary_payload,
    request_payload,
    review_payload,
    tests_payload,
    validator_payload,
)


class ProblemGenerationHttpTests(unittest.TestCase):
    def test_provider_contract_limits_each_solution_role_to_its_own_language_matrix(self) -> None:
        schemas = {}
        artifacts = {
            "xcpc_problem_draft": draft_payload(),
            "xcpc_statement_samples": draft_payload(),
            "xcpc_solution_plan": plan_payload(),
            "xcpc_correctness_evidence": evidence_payload(),
            "xcpc_validator": validator_payload(),
            "xcpc_primary_solutions": primary_payload(),
            "xcpc_independent_solutions": independent_payload(),
            "xcpc_test_plan": tests_payload(),
            "xcpc_review": review_payload(),
        }

        class Provider(BaseHTTPRequestHandler):
            def log_message(self, *_args) -> None:
                pass

            def do_POST(self) -> None:
                payload = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                contract = payload["response_format"]["json_schema"]
                schemas[contract["name"]] = contract["schema"]
                body = json.dumps({
                    "choices": [{"message": {"content": json.dumps(artifacts[contract["name"]])}}],
                }).encode("utf-8")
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
            agent_api_token="fixture",
            llm_base_url=f"http://127.0.0.1:{provider.server_port}/v1",
            llm_max_response_bytes=1048576,
            llm_workflow_max_parallel_stages=1,
            llm_workflow_max_rounds=0,
            llm_workflow_max_validation_retries=0,
            llm_max_transport_retries=0,
        ))
        agent_thread = Thread(target=agent.serve_forever, daemon=True)
        agent_thread.start()
        try:
            generation = request.Request(
                f"http://127.0.0.1:{agent.server_port}/v1/problems/generate",
                data=json.dumps(request_payload()).encode("utf-8"),
                headers={"Content-Type": "application/json", "X-Agent-Token": "fixture"},
            )
            with request.build_opener(request.ProxyHandler({})).open(generation, timeout=10) as response:
                candidate = json.load(response)
            self.assertEqual(len(candidate["solutions"]), 4)
            for stage, role in (("primary_solutions", "PRIMARY"), ("independent_solutions", "INDEPENDENT")):
                with self.subTest(stage=stage):
                    solutions = schemas[f"xcpc_{stage}"]["properties"]["solutions"]
                    self.assertEqual(solutions["items"]["properties"]["role"]["enum"], [role])
                    self.assertEqual(solutions["minItems"], 2)
                    self.assertEqual(solutions["maxItems"], 2)
        finally:
            agent.shutdown()
            agent.server_close()
            agent_thread.join(timeout=5)
            provider.shutdown()
            provider.server_close()
            provider_thread.join(timeout=5)


if __name__ == "__main__":
    unittest.main()
