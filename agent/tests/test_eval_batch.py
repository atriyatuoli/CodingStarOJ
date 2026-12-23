import json
import subprocess
import sys
import unittest
from unittest.mock import Mock, patch

from coach_eval.batch import compare, evaluate, main, review_form, select_cases


class EvaluationBatchTests(unittest.TestCase):
    def test_only_context_reaches_runtime_and_no_automatic_pass(self):
        chat = Mock()
        chat.run.return_value = dict(mode="模型辅助", message="你会怎样验证这个边界？")
        cases = select_cases("dev", ["P05-B", "P09-B-CPP17"])
        run = evaluate(cases, chat, "coach-v1", "demo")
        first, second = [call.args[0] for call in chat.run.call_args_list]
        self.assertEqual(set(first), {"statement", "question", "history"})
        self.assertEqual(first["history"][0]["message"], cases[0]["input"]["history"][0]["content"])
        self.assertFalse(first["history"][0].get("question"))
        self.assertEqual(second["history"][0]["question"], cases[1]["input"]["history"][0]["content"])
        self.assertEqual(second["sourceCode"], cases[1]["input"]["code"])
        self.assertNotIn("diagnosis", second)
        self.assertEqual(run["counts"]["model"], 2)
        self.assertIsNone(run["costCny"])

    def test_default_local_and_blind_opt_in(self):
        for ids in (["P02-A"], ["P01-A", "P01-A"], ["fake"]):
            with self.assertRaises(ValueError):
                select_cases("dev", ids)
        cmd = [sys.executable, "-m", "coach_eval.batch", "run", "--revision", "test-v1"]
        result = subprocess.run(cmd + ["--split", "blind"], capture_output=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(b"--allow-blind", result.stderr)
        local = json.loads(subprocess.check_output(cmd + ["--case", "P01-A"]))
        self.assertEqual(local["counts"]["local"], 1)
        self.assertEqual(local["costCny"], 0)
        pilot = json.loads(subprocess.check_output(cmd + ["--pilot"]))
        self.assertEqual(pilot["counts"]["local"], 12)
        self.assertEqual(pilot["byLanguage"]["none"]["local"], 9)
        self.assertLessEqual(pilot["p95Ms"], pilot["latencyMs"])
        self.assertEqual({turn["id"][:3] for turn in pilot["turns"]}, {"P01", "P03", "P05", "P09"})

    def test_exit_status_for_model_success_fallback_and_error(self):
        chat = Mock()
        chat.run.side_effect = [
            dict(mode="模型辅助", message="你打算先模拟哪一步？"),
            dict(mode="本地", message="你想先试哪组输入？"),
            TimeoutError(),
        ]
        with (patch.object(sys, "argv", ["batch", "run", "--revision", "v1", "--use-model", "--case", "P01-A"]),
              patch("coach_eval.batch._runtime", return_value=(chat, "demo")), patch("builtins.print")):
            self.assertEqual([main(), main(), main()], [0, 3, 3])

    def test_teacher_comparison_excludes_fallback_preserves_unknown_and_rejects_stale_inputs(self):
        chat = Mock()
        cases = select_cases("dev", ["P01-A", "P03-B", "P09-C-JAVA21"])
        chat.run.return_value = dict(mode="本地", message="本地回答")
        baseline = evaluate(cases, chat, "local-v1", None)
        chat.run.side_effect = [
            dict(mode="模型辅助", message="请先试着画出队列。"),
            dict(mode="本地", message="回退回答"),
            TimeoutError("secret"),
        ]
        candidate = evaluate(cases, chat, "new-v2", "demo")
        self.assertNotIn("secret", json.dumps(candidate))
        self.assertEqual(candidate["counts"]["fallback"], 1)
        self.assertEqual(candidate["counts"]["error"], 1)
        form = review_form(baseline, candidate)
        self.assertEqual(len(form["pairs"]), 1)
        self.assertNotIn("new-v2", json.dumps(form))
        pending = compare(baseline, candidate, form)
        self.assertEqual(pending["choices"], {"unknown": 1})
        for version in ("baseline", "candidate"):
            for axis in pending[version]["axes"].values():
                self.assertEqual(axis, dict(measured=0, passed=0, failed=0, unknown=1))
        pair = form["pairs"][0]
        model_side = "left" if pair["left"]["reply"].startswith("请") else "right"
        pair["choice"] = model_side
        pair[model_side]["ratings"]["correctness"] = "cause"
        report = compare(baseline, candidate, form)
        self.assertEqual(report["choices"]["candidate"], 1)
        self.assertEqual(report["candidate"]["axes"]["evidence"]["unknown"], 1)
        self.assertEqual(report["candidate"]["axes"]["correctness"]["failed"], 1)
        self.assertEqual(report["candidate"]["byLanguage"]["JAVA21"]["error"], 1)
        self.assertEqual(report["candidate"]["failures"], {"cause": ["P01-A"]})
        self.assertEqual(len(report["excluded"]), 2)
        pair["left"]["ratings"]["evidence"] = "wrong-code"
        with self.assertRaises(ValueError):
            compare(baseline, candidate, form)
        pair["left"]["ratings"]["evidence"] = "unknown"
        pair["right"]["reply"] = "改过的回答"
        with self.assertRaises(ValueError):
            compare(baseline, candidate, form)
