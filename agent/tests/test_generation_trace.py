import json
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest


class GenerationTraceTests(unittest.TestCase):
    def test_usage_cli_combines_restarts_and_reports_missing_usage(self):
        with TemporaryDirectory() as folder:
            for index, hit in enumerate((50, None)):
                event = dict(task="apg_demo", event="agent.model.timing", stage="review",
                             transportMs=100, promptTokens=200, content="PRIVATE")
                if hit is not None:
                    event.update(cachedTokens=hit, providerCost=0.003)
                (Path(folder) / f"{index}.err.log").write_text(json.dumps(event), encoding="utf-8")
            command = [sys.executable, "-m", "codingstar_agent.generation_trace", "apg_demo",
                       "--usage", "--directory", folder]
            result = subprocess.run(command, text=True, capture_output=True, check=True)
            self.assertNotIn("PRIVATE", result.stdout + result.stderr)
            review = json.loads(result.stdout)["byStage"]["review"]
            self.assertEqual(review["cacheHitPercent"], 25)
            self.assertEqual(review["promptTokens"], 400)
            self.assertEqual(review["providerCost"], 0.003)
            self.assertEqual(review["cacheReportedCalls"], 1)

    def test_read_only_filter_across_restarts(self):
        with TemporaryDirectory() as folder:
            root = Path(folder)
            event = {"task": "apg_demo", "event": "agent.model.validation", "rule": "TOKEN_COUNT",
                     "location": "problem.samples[1].inputData", "line": 2, "content": "PRIVATE",
                     "errorMessage": "PRIVATE", "expectedTokens": 5, "actualTokens": 1}
            (root / "one.err.log").write_text("broken apg_demo\n" + json.dumps(event) + "\n" +
                                             json.dumps(dict(event, task="apg_demo2")), encoding="utf-8")
            (root / "two.err.log").write_text(json.dumps(dict(event, rule="PRIVATE", location="PRIVATE")),
                                              encoding="utf-8")
            command = [sys.executable, "-m", "codingstar_agent.generation_trace", "apg_demo",
                       "--directory", folder]
            result = subprocess.run(command, text=True, capture_output=True, check=True)
            self.assertNotIn("PRIVATE", result.stdout + result.stderr)
            rows = [json.loads(line) for line in result.stdout.splitlines()]
            self.assertEqual([r["task"] for r in rows], ["apg_demo", "apg_demo"])
            self.assertEqual([r["actualTokens"] for r in rows if r.get("rule") == "TOKEN_COUNT"], [1])
            command[3] = "apg_missing"
            self.assertEqual(subprocess.run(command, capture_output=True).returncode, 1)
