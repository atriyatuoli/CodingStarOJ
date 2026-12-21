from concurrent.futures import ThreadPoolExecutor
from threading import Event
import time
from uuid import uuid4
from codingstar_agent.quota import ProviderCapacityError
from urllib.error import HTTPError
from urllib import request
import json
import unittest
from tempfile import TemporaryDirectory
from unittest.mock import patch
from problem_replay import replay
from test_problem_generation import request_payload


class ProblemGenerationHttpTests(unittest.TestCase):
    def test_deferred_review_http_outcomes_and_no_premature_review(self):
        for mode in ("valid", "review_changes", "review_invalid"):
            with self.subTest(mode=mode), replay(mode) as (port, schemas, calls):
                def post(route, body):
                    headers = {"X-Agent-Token":"fixture-agent-token", "X-AI-Protocol":"1",
                               "X-AI-Task":"apg_review", "X-AI-Attempt":"1", "X-AI-Request":str(uuid4()),
                               "X-AI-Deadline-Ms":str(int(time.time()*1000)+30000), "X-AI-Review":"sandbox-v1"}
                    req = request.Request(f"http://127.0.0.1:{port}/v1/problems/{route}",
                                          data=json.dumps(body).encode(), headers=headers)
                    with request.build_opener(request.ProxyHandler({})).open(req, timeout=10) as response:
                        return json.load(response)
                package = post("generate",request_payload())
                self.assertEqual(calls["xcpc_test_plan"], 0)
                self.assertTrue(package["_meta"]["draftOnly"])
                self.assertEqual(list(calls)[-1], "xcpc_correctness_evidence")
                self.assertEqual(calls["xcpc_correctness_evidence"], 1)
                self.assertEqual([e["type"] for e in package["correctnessEvidence"]],
                                 ["MATHEMATICAL_INVARIANT", "EXECUTABLE_ORACLE"])
                self.assertEqual(package["testCases"], [])
                for stage in ("xcpc_problem_draft", "xcpc_statement_samples"):
                    props = schemas[stage]["properties"]["problem"]["properties"]
                    self.assertNotIn("sampleOutput", props)
                    self.assertNotIn("statementContent", props)
                    self.assertNotIn("outputData", props["samples"]["items"]["properties"])
                problem = package["problem"]
                self.assertEqual(problem["statementFormat"], "MARKDOWN")
                self.assertEqual(problem["statementContent"], "## 题目描述\n\n请原样输出整数 $n$。\n\n"
                                 "## 输入格式\n\n一个整数 $n$。\n\n## 输出格式\n\n输出 $n$ 并换行。\n\n"
                                 "## 数据范围\n\n$1 \\le n \\le 100$")
                self.assertNotIn("sampleOutput", problem)
                for sample in problem["samples"]:
                    self.assertNotIn("outputData", sample)
                    # The teacher service runs the echo solution before submitting an approved package.
                    sample["outputData"] = sample["inputData"]
                problem["sampleOutput"] = problem["samples"][0]["outputData"]
                approved = {k: package[k] for k in ("problem", "inputSpec", "solutionPlan")}
                before = calls.copy()
                body = {**request_payload(), "_phase": "tests", "_approved": approved}
                if mode == "valid":
                    with self.assertRaises(HTTPError) as bad:
                        post("generate", {**body, "_testRetry": "untrusted text"})
                    self.assertEqual(bad.exception.code, 400)
                    body["_testRetry"] = "GENERATOR_INVALID"
                result = post("generate", body)
                self.assertEqual(dict(calls - before), {"xcpc_test_plan": 1})
                package["testCases"] = result["testCases"]
                self.assertEqual(package.pop("review"), {"pendingSandbox": True})
                package.pop("_meta")
                self.assertEqual(calls["xcpc_review"], 0)
                checks = dict(samples=2,cases=8,solutions=4,validatorPassed=True,differentialPassed=True)
                body = dict(request=request_payload()["request"],package=package,checks=checks)
                if mode == "review_invalid":
                    with self.assertRaises(HTTPError) as err:
                        post("review",body)
                    with err.exception as response:
                        result = json.load(response)
                    self.assertEqual(result["diagnostic"]["rule"], "REVIEW_ISSUE_TOO_LONG")
                    self.assertNotIn("private-marker", json.dumps(result))
                    self.assertEqual(calls["xcpc_review"], 2)
                else:
                    result = post("review",body)
                    self.assertEqual(result["review"]["approved"], mode == "valid")
                    self.assertEqual(result["_meta"]["stages"][-1]["status"],
                                     "COMPLETED" if mode == "valid" else "CHANGES_REQUESTED")
                    self.assertEqual(result["_meta"]["stages"][-1].get("repairTargets", []),
                                     [] if mode == "valid" else ["TEST_CASES"])
                    self.assertEqual(calls["xcpc_review"], 1)

    def test_validation_log_identifies_failed_call_without_answer_capture(self):
        for mode, rule in (("token_count", "TOKEN_COUNT"), ("empty", "EMPTY_RESPONSE"),
                           ("truncated", "OUTPUT_TRUNCATED"), ("bad_json", "INVALID_JSON"),
                           ("duplicate", "DUPLICATE_INPUT")):
            with self.subTest(mode=mode), replay(mode) as (port, _, calls):
                headers = {"X-Agent-Token": "fixture-agent-token", "X-AI-Protocol": "1",
                           "X-AI-Task": "apg_log", "X-AI-Attempt": "2", "X-AI-Request": str(uuid4()),
                           "X-AI-Deadline-Ms": str(int(time.time() * 1000) + 15000)}
                req = request.Request(f"http://127.0.0.1:{port}/v1/problems/generate",
                                      data=json.dumps(request_payload()).encode(), headers=headers)
                with self.assertLogs("codingstar_agent.requests", level="INFO") as logs:
                    with self.assertRaises(HTTPError) as failure:
                        request.build_opener(request.ProxyHandler({})).open(req, timeout=10)
                    with failure.exception as response:
                        self.assertEqual(response.code, 502)
                        result = json.load(response)
                        self.assertEqual(result["diagnostic"]["rule"],
                                         rule if mode == "duplicate" else "INVALID_OUTPUT")
                        rejected = [s for s in result["_meta"]["stages"] if s["status"] == "FAILED"]
                        self.assertEqual([s["rule"] for s in rejected], [rule, rule])
                        if mode == "token_count":
                            self.assertEqual(rejected[0]["sample"], 2)
                            self.assertEqual(rejected[0]["line"], 2)
                        self.assertNotIn("private-marker", str(result))
                events = [json.loads(r.getMessage()) for r in logs.records]
                failures = [e for e in events if e["event"] == "agent.model.validation"]
                self.assertEqual([e["rule"] for e in failures], [rule, rule])
                self.assertEqual(len({e["modelRequest"] for e in failures}), 2)
                for event in failures:
                    self.assertEqual(event["attempt"], "2")
                    self.assertTrue(any(e["event"] == "agent.model.timing" and
                                        e.get("modelRequest") == event["modelRequest"] for e in events))
                for secret in ("private-marker", "fixture-agent-token", "Echo one integer", "inputSpec"):
                    self.assertNotIn(secret, str(events))
                if mode == "token_count":
                    self.assertEqual(sum(calls.values()), 2)
                    self.assertEqual(failures[0]["location"], "problem.samples[1].inputData")
                    self.assertEqual([failures[0][k] for k in ("line", "expectedTokens", "actualTokens")],
                                     [2, 5, 1])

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
        for mode, rule, count in [("duplicate", "DUPLICATE_INPUT", 2), ("unavailable", "PROVIDER_5XX", 1),
                                  ("truncated_plan", "INVALID_OUTPUT", 1)]:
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

        with (TemporaryDirectory() as directory,
              patch.dict("os.environ", AGENT_COACH_LEDGER=directory + "/charges.db"),
              replay("valid", capacity=Capacity(), coach_local_free=True) as (port, _, calls)):
            context = {}
            def post(path, task, payload):
                headers = {"X-Agent-Token": "fixture-agent-token", "X-AI-Protocol": "1",
                           "X-AI-Task": task, "X-AI-Attempt": "1", "X-AI-Request": str(uuid4()),
                           "X-AI-Deadline-Ms": str(int(time.time() * 1000) + 15000)}
                if task.startswith("apg_"):
                    context.update(headers)
                req = request.Request(f"http://127.0.0.1:{port}/v1/{path}",
                                      data=json.dumps(payload).encode(), headers=headers)
                with request.build_opener(request.ProxyHandler({})).open(req, timeout=12) as response:
                    return response.status
            with ThreadPoolExecutor(1) as worker:
                task = worker.submit(post, "problems/generate", "apg_fixture", request_payload())
                try:
                    self.assertTrue(waiting.wait(4))
                    url = f"http://127.0.0.1:{port}/v1/problems/progress"
                    opener = request.build_opener(request.ProxyHandler({}))
                    with opener.open(request.Request(url, headers=context), timeout=2) as response:
                        rows = json.load(response)["stages"]
                        self.assertEqual([r["status"] for r in rows], ["STARTED", "COMPLETED", "STARTED"])
                        self.assertEqual(response.headers["X-AI-Request"], context["X-AI-Request"])
                        self.assertNotIn("inputData", str(rows))
                    for key, value, expected in (("X-Agent-Token", "wrong", 401), ("X-AI-Task", "apg_other", 404)):
                        with self.assertRaises(HTTPError) as failure:
                            opener.open(request.Request(url, headers={**context, key: value}), timeout=2)
                        self.assertEqual(failure.exception.code, expected)
                    self.assertEqual(sum(calls.values()), 1)
                    self.assertEqual(post("coach/step", "coach_fixture", {"action": "DIAGNOSE",
                        "statement": "Read an integer", "sourceCode": "print(1)", "language": "PYTHON"}), 200)
                    self.assertFalse(task.done())
                finally:
                    release.set()
                self.assertEqual(task.result(timeout=10), 200)
                with self.assertRaises(HTTPError) as expired:
                    opener.open(request.Request(url, headers=context), timeout=2)
                self.assertEqual(expired.exception.code, 404)
                self.assertEqual(calls["xcpc_statement_samples"], 1)

    def test_manual_retry_reuses_validated_artifacts_across_agent_restart(self):
        def post(port, body, limit=64):
            headers = {"X-Agent-Token": "fixture-agent-token", "X-AI-Protocol": "1",
                       "X-AI-Task": "apg_" + uuid4().hex, "X-AI-Attempt": "1",
                       "X-AI-Request": str(uuid4()), "X-AI-Checkpoint": "1", "X-AI-Model-Limit": str(limit),
                       "X-AI-Deadline-Ms": str(int(time.time() * 1000) + 15000)}
            req = request.Request(f"http://127.0.0.1:{port}/v1/problems/generate",
                                  data=json.dumps(body).encode(), headers=headers)
            try:
                response = request.build_opener(request.ProxyHandler({})).open(req, timeout=10)
            except HTTPError as exc:
                response = exc
            with response:
                return response.status, json.load(response)

        with replay("unavailable") as (port, _, calls):
            status, failed = post(port, request_payload())
            self.assertEqual(status, 502)
            self.assertEqual(calls["xcpc_test_plan"], 1)
            saved = failed["_meta"]["checkpoint"]
            self.assertEqual(len(saved["artifacts"]), 7)
        with replay("duplicate") as (port, _, calls):
            status, failure = post(port, {**request_payload(), "_resume": saved})
            self.assertEqual(status, 502)
            self.assertEqual(failure["diagnostic"]["rule"], "DUPLICATE_INPUT")
            self.assertEqual(dict(calls), {"xcpc_test_plan": 1})
        with replay("valid") as (port, _, calls):
            status, result = post(port, {**request_payload(), "_resume": saved})
            self.assertEqual(status, 200)
            self.assertEqual(dict(calls), {"xcpc_test_plan": 1, "xcpc_review": 1})
            self.assertEqual(sum(s["status"] == "REUSED" for s in result["_meta"]["stages"]), 7)
            self.assertEqual(result["_meta"]["modelCalls"], 2)
            calls.clear()
            saved["artifacts"]["validator"]["value"]["sourceCode"] = "tampered"
            status, _ = post(port, {**request_payload(), "_resume": saved})
            self.assertEqual(status, 200)
            self.assertEqual(dict(calls), {"xcpc_validator": 1, "xcpc_test_plan": 1, "xcpc_review": 1})
            calls.clear()
            changed = request_payload()
            changed["request"]["topicHint"] = "an entirely different problem"
            status, _ = post(port, {**changed, "_resume": saved}, 1)
            self.assertNotEqual(status, 200)
            self.assertEqual(dict(calls), {"xcpc_problem_draft": 1})

    def test_interruption_never_replays_the_timed_out_stage(self):
        for mode, expected_calls, expected_status in [("timeout_three", 1, 504), ("timeout_always", 1, 504)]:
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
