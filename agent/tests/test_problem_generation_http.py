from concurrent.futures import ThreadPoolExecutor
from threading import Event
import time
from uuid import uuid4
from codingstar_agent.quota import ProviderCapacityError
from urllib.error import HTTPError
from urllib import request
import json
import unittest
from problem_replay import replay
from test_problem_generation import request_payload


class ProblemGenerationHttpTests(unittest.TestCase):
    def test_provider_contract_limits_each_solution_role_to_its_own_language_matrix(self) -> None:
        with replay("valid") as (port, schemas, calls):
            generation = request.Request(
                f"http://127.0.0.1:{port}/v1/problems/generate",
                data=json.dumps(request_payload()).encode("utf-8"),
                headers={"Content-Type": "application/json", "X-Agent-Token": "fixture-agent-token"},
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

    def test_exhausted_validation_and_uncertain_provider_failure(self):
        for mode, rule, count in [("duplicate", "DUPLICATE_INPUT", 2), ("unavailable", "PROVIDER_5XX", 1)]:
            with self.subTest(mode=mode), replay(mode) as (port, schemas, calls):
                generation = request.Request(f"http://127.0.0.1:{port}/v1/problems/generate",
                    data=json.dumps(request_payload()).encode(), headers={"X-Agent-Token": "fixture-agent-token"})
                with self.assertRaises(HTTPError) as failure:
                    request.build_opener(request.ProxyHandler({})).open(generation, timeout=10)
                with failure.exception as response:
                    self.assertEqual(response.code, 502)
                    self.assertEqual(json.load(response)["diagnostic"], {"stage": "test_plan", "rule": rule})
                self.assertEqual(calls["xcpc_test_plan"], count)
                self.assertEqual(calls["xcpc_review"], 0)

    def test_coach_completes_while_problem_branch_waits_for_permit(self):
        waiting, release = Event(), Event()

        class Capacity:
            def acquire(self, invocation):
                if invocation.headers["X-AI-Task"].startswith("apg_") and invocation.model_calls and not release.is_set():
                    raise ProviderCapacityError()
                return str(uuid4())

            def wait(self, _seconds):
                waiting.set()
                if not release.wait(4):
                    raise AssertionError("student did not finish before permit release")

            def finish(self, permit, confirmed):
                pass

        with replay("valid", capacity=Capacity()) as (port, _, calls):
            def post(path, task, payload):
                headers = {"X-Agent-Token": "fixture-agent-token", "X-AI-Protocol": "1",
                           "X-AI-Task": task, "X-AI-Attempt": "1", "X-AI-Request": str(uuid4()),
                           "X-AI-Deadline-Ms": str(int(time.time() * 1000) + 15000)}
                req = request.Request(f"http://127.0.0.1:{port}/v1/{path}",
                                      data=json.dumps(payload).encode(), headers=headers)
                with request.build_opener(request.ProxyHandler({})).open(req, timeout=12) as response:
                    return response.status
            with ThreadPoolExecutor(1) as worker:
                task = worker.submit(post, "problems/generate", "apg_fixture", request_payload())
                try:
                    self.assertTrue(waiting.wait(4))
                    self.assertEqual(sum(calls.values()), 1)
                    self.assertEqual(post("coach/step", "coach_fixture", {"action": "DIAGNOSE",
                        "statement": "Read an integer", "sourceCode": "print(1)", "language": "PYTHON"}), 200)
                    self.assertFalse(task.done())
                finally:
                    release.set()
                self.assertEqual(task.result(timeout=10), 200)
                self.assertEqual(calls["xcpc_statement_samples"], 1)

    def test_interruption_replays_only_the_timed_out_stage_at_most_three_times(self):
        for mode, expected_calls, expected_status in [("timeout_three", 4, 200), ("timeout_always", 4, 504)]:
            with self.subTest(mode=mode), replay(mode) as (port, _, calls):
                req = request.Request(f"http://127.0.0.1:{port}/v1/problems/generate",
                    data=json.dumps(request_payload()).encode(), headers={"X-Agent-Token": "fixture-agent-token"})
                try:
                    response = request.build_opener(request.ProxyHandler({})).open(req, timeout=15)
                except HTTPError as exc:
                    response = exc
                with response:
                    self.assertEqual(response.status, expected_status)
                self.assertEqual(calls["xcpc_test_plan"], expected_calls)
                self.assertEqual(calls["xcpc_review"], int(expected_status == 200))
                self.assertTrue(all(count == 1 for name, count in calls.items() if name != "xcpc_test_plan"))
