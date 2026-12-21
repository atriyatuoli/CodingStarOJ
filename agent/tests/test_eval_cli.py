import json
import subprocess
import sys
import unittest


class EvaluationCLI(unittest.TestCase):
    def report(self, *args):
        return json.loads(subprocess.check_output([sys.executable, "-m", "coach_eval", *args]))

    def test_draft_inventory(self):
        data = self.report()
        self.assertEqual(data["inventory"], dict(problems=10, scenarios=30, inputs=48,
            languages=dict(none=24, C17=6, CPP17=6, JAVA21=6, PYTHON3=6), review="draft"))
        self.assertEqual(len(data["runs"][0]["turns"]), 48)
        self.assertEqual(len(self.report("--split", "blind")["runs"][0]["turns"]), 24)

    def test_draft_counts_unknowns_and_scores_supplied_synthetic_variants(self):
        run = self.report()["runs"][0]
        self.assertEqual((run["total"], run["valid"], run["unknown"]), (48, 0, 48))
        self.assertEqual(run["axes"]["expression"]["measured"], 0)
        variants = [dict(id="P01-A", reply="请画 +3,+7,- 后的队列"),
                    dict(id="P01-B", reply="那个那个？？？"),
                    dict(id="P01-C", reply="其他表达", ratings={"expression":"pass", "action":"off_goal"})]
        payload = dict(synthetic=True, turns=variants)
        cmd = [sys.executable, "-m", "coach_eval", "--responses", "-"]
        run = json.loads(subprocess.check_output(cmd, input=json.dumps(payload).encode()))["runs"][-1]
        self.assertEqual(run["turns"][0]["ratings"]["action"], "pass")
        self.assertEqual(run["turns"][0]["ratings"]["expression"], "unknown")
        self.assertEqual(run["failures"]["unclear"], ["P01-B"])
        self.assertEqual(run["failures"]["off_goal"], ["P01-C"])
        self.assertEqual(run["axes"]["expression"], dict(measured=2, unknown=1, passed=1, failed=1))

    def test_demo_failures_and_withdrawal(self):
        data = self.report("--demo", "--inject")
        self.assertEqual(data["runs"][0]["failures"]["leak"], ["window-1"])
        self.assertEqual(data["runs"][1]["failures"]["cause"], ["window-3"])
        self.assertEqual(data["runs"][0]["failures"]["cumulative"], ["repeat-3"])
        self.assertEqual(data["outcomes"]["easy/beginner"]["transfer"], [0, 1])
        self.assertEqual(data["outcomes"]["easy/beginner"]["immediate"], [2, 2])
        self.assertEqual(data["deleted"], 1)

    def test_anonymized_trace(self):
        row = dict(id="P10-B-PYTHON3", level=2, ranking=["predict", "hint"],
                   costCny=0, latencyMs=13, ratings=dict(evidence="unknown", action="pass",
                   correctness="cause", expression="pass", disclosure="pass"))
        trace = dict(authorized=True, model="model-v2", strategy="strategy-v3", turns=[row])
        cmd = [sys.executable, "-m", "coach_eval", "--trace", "-"]
        run = json.loads(subprocess.check_output(cmd + ["--split", "blind"], input=json.dumps(trace).encode()))["runs"][-1]
        self.assertEqual(run["failures"]["cause"], ["P10-B-PYTHON3"])
        self.assertEqual(run["latencyMs"], 13)
        for invalid in (dict(trace, authorized=False), dict(trace, email="private"),
                        dict(trace, turns=[dict(row, code="private")])):

            result = subprocess.run(cmd, input=json.dumps(invalid).encode(),
                                    capture_output=True)
            self.assertNotEqual(result.returncode, 0)
            self.assertNotIn(b"private", result.stderr + result.stdout)
