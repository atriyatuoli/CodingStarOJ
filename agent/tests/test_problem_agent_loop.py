import json
import os
from concurrent.futures import ThreadPoolExecutor
from threading import Event
from unittest import TestCase, skipUnless
from unittest.mock import Mock, patch
from uuid import uuid4

from problem_agent.config import MYSQL_DIR
from problem_agent.domain import Exploration
from problem_agent.infrastructure.external import FunctionModel, Judge, ServiceError, Uncertain
from problem_agent.loop import AgentLoop
from problem_agent.runtime import ProblemAgent
from problem_agent.tools import Denied, validate


def decision(name, **arguments):
    return {"call": {"name": name, "arguments": arguments}, "tokens": 12}


def fixture():
    model, judge = Mock(), Mock()
    model.decide.side_effect = [
        decision("write_artifact", source="private-broken"),
        decision("compile"),
        decision("write_artifact", source="private-fixed"),
        decision("compile"),
        decision("run"),
        decision("request_transition", target="MODEL"),
    ]
    judge.compile.side_effect = [
        ("COMPILE_ERROR", {"feedback": "private-diagnostic"}),
        ("COMPILED", {"program": {"artifact": "private-binary"}}),
    ]
    judge.run.return_value = ("SAMPLE_PASSED", {"answer": 3})
    return model, judge


class PolicyTests(TestCase):
    def test_draft_uses_exact_sample_and_requires_trusted_execution(self):
        judge = Judge(None)
        result = dict(trustedMetrics=True, exitCode=0, timedOut=False, memoryExceeded=False,
                      outputExceeded=False, stdout=" 42\n")
        judge.invoke = Mock(return_value=result)
        def run():
            return judge.sample("task", "request", {"artifact": "test"}, "6 7\n", "42")[0]
        self.assertEqual(run(), "SAMPLE_PASSED")
        self.assertEqual(judge.invoke.call_args.kwargs["input"], "6 7\n")
        result["stdout"] = "42 42"
        self.assertEqual(run(), "WRONG_ANSWER")
        result.update(stdout="42", timedOut=True)
        self.assertEqual(run(), "RUN_ERROR")
        result["trustedMetrics"] = False
        with self.assertRaises(ServiceError):
            run()

    def test_draft_does_not_accept_forged_pass_or_incomplete_artifacts(self):
        state = Exploration("t", "c", drafting=True)
        proposal = dict(source="main", input_domain="positive n", objective="count",
                        sample_input="5", sample_output="1")
        for call in [decision("propose_std", **proposal, passed=True),
                     decision("propose_std", **(proposal | {"sample_output": "1 2"})),
                     decision("propose_std", **(proposal | {"objective": " "})),
                     decision("request_transition", target="MODEL"), decision("approve")]:
            with self.assertRaises(Denied):
                validate(state, call["call"])
        state.phase, state.passed, state.program = "AUTHORING", True, {"artifact": "test"}
        with self.assertRaises(Denied):
            validate(state, decision("write_statement", title="title")["call"])

    def test_role_phase_and_unverified_transition(self):
        state = Exploration("t", "c", source="code")
        for role, name in [("solver", "compile"), ("explorer", "request_transition")]:
            with self.assertRaises(Denied):
                validate(state, decision(name)["call"], role)
        state.phase = "MODEL"
        with self.assertRaises(Denied):
            validate(state, decision("compile")["call"])

    @patch("problem_agent.infrastructure.external.post")
    def test_unconfirmed_provider_keeps_permit_and_counts_malformed_responses(self, post):
        with patch("problem_agent.infrastructure.external.ProviderQuota"):
            model = FunctionModel(Mock(llm_base="https://example.invalid", api_key="fixture"))
        state = Exploration("t", "c")
        post.return_value = {"choices": [], "usage": {"total_tokens": 7}}
        self.assertEqual(model.decide(state, "test", "a"), {"call": {}, "tokens": 7})
        post.side_effect = Uncertain()
        with self.assertRaises(Uncertain):
            model.decide(state, "test", "b")
        model.quota.finish.assert_called_with(model.quota.acquire.return_value, False)


@skipUnless((MYSQL_DIR / ".env").exists() or os.getenv("PROBLEM_MYSQL_HOST"), "requires MySQL")
class LoopTests(TestCase):
    def setUp(self):
        self.enterContext(patch.dict(os.environ, PROBLEM_MYSQL_TEST="1"))
        self.agent = ProblemAgent(owner="81")
        self.assertEqual(self.agent.store.config["database"], "problem_agent_test")
        self.tid = self.agent.create(uuid4().hex, "prefix")["task_id"]
        self.addCleanup(self.cleanup)
        self.model, self.judge = fixture()
        self.runner = AgentLoop(self.agent, self.model, self.judge)

    def cleanup(self):
        with self.agent.store.transaction() as cur:
            cur.execute("DELETE FROM events WHERE task_id=%s", (self.tid,))
            cur.execute("DELETE FROM tasks WHERE id=%s", (self.tid,))

    def test_repair_and_replay(self):
        state = self.runner.run(self.tid)
        self.assertEqual(state["candidate"]["phase"], "MODEL")
        self.assertEqual(state["candidate"]["version"], 3)
        self.assertEqual(state["budget"]["reported_tokens"], 72)
        self.assertEqual(self.model.decide.call_args_list[2].args[0].feedback, "private-diagnostic")
        self.assertEqual(self.judge.compile.call_args.args[-1], "private-fixed")
        self.assertEqual(self.runner.run(self.tid), state)
        self.assertEqual(self.model.decide.call_count, 6)
        self.assertNotIn("private", json.dumps(self.agent.history(self.tid)))

    def test_invalid_calls_never_reach_judge(self):
        self.agent.write_scripted(self.tid)
        self.model.decide.side_effect = [
            decision("compile", workspace_id="other"), decision("unknown"),
            decision("write_artifact", source="x" * 16385),
            decision("request_transition", target="MODEL"),
        ]
        state = self.runner.run(self.tid, max_model_calls=4)
        self.assertEqual(state["status"], "BUDGET_EXHAUSTED")
        self.assertEqual(sum(e["last_action"] == "TOOL_DENIED" for e in self.agent.history(self.tid)), 4)
        self.assertFalse(self.judge.mock_calls)

    def test_size_guard_at_write_step(self):
        self.model.decide.side_effect = [decision("write_artifact", source="好" * 6000)]
        state = self.runner.run(self.tid, max_model_calls=1)
        self.assertEqual(state["last_result"], "TOOL_DENIED")
        self.assertNotIn("primary_digest", state["candidate"])
        self.assertFalse(self.judge.mock_calls)

    def test_replay_live_repair_sequence_with_redacted_arguments(self):
        # The provider added an illegal wrapper on the first run request.
        model, judge = fixture()
        self.agent.write_scripted(self.tid)
        model.decide.side_effect = [
            decision("compile"), decision("write_artifact", source="fixed"), decision("compile"),
            decision("run", parameters={}), decision("run"), decision("request_transition", target="MODEL"),
        ]
        state = AgentLoop(self.agent, model, judge).run(self.tid)
        self.assertEqual(state["candidate"]["phase"], "MODEL")
        self.assertEqual(judge.run.call_count, 1)
        self.assertEqual([e["last_action"] for e in self.agent.history(self.tid)
                          if e["last_action"] not in {"CREATE", "STARTED", "MODEL_REQUEST", "MODEL_RESULT",
                                                     "TOOL_REQUEST"}],
                         ["WRITE_PRIMARY", "COMPILE_ERROR", "WRITE_PRIMARY", "COMPILED",
                          "TOOL_DENIED", "SAMPLE_PASSED", "MODEL_READY"])

    def test_zero_budget_no_io(self):
        self.assertEqual(self.runner.run(self.tid, max_tool_calls=0)["status"], "BUDGET_EXHAUSTED")
        self.assertFalse(self.judge.mock_calls or self.model.mock_calls)

    def test_judge_outage_is_not_a_compiler_error(self):
        self.judge.compile.side_effect = ServiceError("HTTP_429")
        state = self.runner.run(self.tid)
        self.assertEqual((state["status"], state["last_result"]), ("PAUSED", "JUDGE_FAILURE"))

    def test_timeout_never_retried(self):
        self.model.decide.side_effect = Uncertain()
        state = self.runner.run(self.tid)
        self.assertEqual(state["status"], "UNCERTAIN")
        self.assertEqual(self.runner.run(self.tid), state)
        self.assertEqual(self.model.decide.call_count, 1)

    def test_recovery_after_model_commit_before_tool(self):
        state, _ = self.runner.reserve(self.tid, {"max_model_calls": 1, "max_tool_calls": 1,
                                                  "max_reported_tokens": 10})
        reply = decision("write_artifact", source="x")
        self.assertTrue(self.runner.settle(self.tid, state.pending, "MODEL_RESULT", reply))
        self.assertFalse(self.runner.settle(self.tid, state.pending, "MODEL_RESULT", reply))
        result = AgentLoop(self.agent, self.model, self.judge).run(self.tid)
        self.assertEqual(result["candidate"]["version"], 2)
        self.assertEqual(result["budget"]["reported_tokens"], 12)
        self.assertFalse(self.model.mock_calls)

    def test_crash_after_reservation(self):
        self.runner.clock = lambda: 0
        self.runner.reserve(self.tid, {"max_model_calls": 2, "max_tool_calls": 2, "max_reported_tokens": 10})
        self.assertEqual(AgentLoop(self.agent).run(self.tid)["status"], "UNCERTAIN")

    def test_concurrent_start_pause_resume_cancel(self):
        started, release = Event(), Event()

        def wait_for_cancel(*args):
            started.set()
            release.wait(10)
            return decision("compile")

        self.model.decide.side_effect = wait_for_cancel
        with ThreadPoolExecutor(1) as pool:
            future = pool.submit(self.runner.run, self.tid)
            self.assertTrue(started.wait(5))
            self.assertTrue(self.runner.run(self.tid)["pending_request"])
            self.runner.control(self.tid, "pause")
            self.assertEqual(self.runner.run(self.tid)["status"], "PAUSED")
            self.runner.control(self.tid, "resume")
            cancelled = self.runner.control(self.tid, "cancel")
            release.set()
            self.assertEqual(future.result(), cancelled)
        self.assertEqual(self.model.decide.call_count, 1)
        self.assertFalse(self.judge.mock_calls)
