import json
import unittest

from problem_agent.domain import TaskEvent, replay
from problem_agent.progress import timeline
from problem_agent.report import render


class ProgressTests(unittest.TestCase):
    def history(self, feedback, timed=True):
        data = [
            ("CREATE", {}),
            ("DRAFT_STARTED", dict(max_tool_calls=20, max_model_calls=20, max_reported_tokens=80000)),
            ("MODEL_REQUEST", dict(request_id="abc", expires=100)),
            ("MODEL_RESULT", dict(tokens=32, call={"name":"compile", "arguments":{"private":"SECRET"}})),
            ("TOOL_REQUEST", dict(request_id="def", expires=100)),
            ("TOOL_DENIED", dict(feedback=feedback)),
        ]
        events = [TaskEvent(i, name, json.dumps(body | ({"_at_ms": i*123} if timed else {})))
                  for i, (name, body) in enumerate(data, 1)]
        return replay("task", "root", events)

    def test_trace_matches_request_and_redacts(self):
        history = self.history("TOOL_FORBIDDEN")
        trace = timeline(history)
        self.assertNotIn("SECRET", json.dumps(history))
        row = trace["events"][-1]
        self.assertEqual(row["elapsed_ms"], 123)
        self.assertEqual(row["request_id"], "def")
        self.assertEqual(row["error_code"], "TOOL_FORBIDDEN")
        self.assertEqual(trace["events"][3]["tokens"], 32)
        self.assertIn("TOOL_FORBIDDEN", render(trace))

    def test_old_events_unknown_diagnostics_and_escaping(self):
        trace = timeline(self.history("SECRET", timed=False))
        self.assertNotIn("SECRET", json.dumps(trace))
        self.assertNotIn("elapsed_ms", trace["events"][-1])
        trace["events"][-1]["summary"] = "<script>alert(1)</script>"
        self.assertNotIn("<script>", render(trace))
