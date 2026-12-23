import csv
import io
import json
import subprocess
import sys
import unittest
from pathlib import Path


class ReplayTests(unittest.TestCase):
    def test_subscription_does_not_report_zero_cost(self):
        from tools.coach_replay import replay, FIELDS
        stream = io.StringIO()
        writer = csv.writer(stream, delimiter='\t')
        writer.writerow(FIELDS)
        writer.writerow(['cloud', 'HINT', 'DONE', 'wa-v1', 'OLLAMA_CLOUD', 'DONE', 'fixture',
                         10, 5, 0, 'NULL', 1, 10, 2, 5, 3, 'NULL'])
        stream.seek(0)
        report = replay(csv.DictReader(stream, delimiter='\t'), None)
        self.assertIsNone(report['peakMicro'])
        self.assertIsNone(report['totalMicro'])
        self.assertEqual(report['effective'], 1)

    def test_replay_charges_unknown_failure_until_it_leaves_the_window(self):
        stream = io.StringIO()
        writer = csv.writer(stream, delimiter='\t')
        writer.writerow('task_id action status protocol basis reason model input_tokens output_tokens reserved_micro actual_micro effective duration_ms access_ms execution_ms delivery_ms run_outcome'.split())
        for index in range(1001):
            if index == 1:
                writer.writerow(['lost', 'HINT', 'FAILED', 'wa-v1', 'SIM', 'TIMEOUT', 'NULL',
                                 'NULL', 'NULL', 1001, 'NULL', 0, 10, 'NULL', 'NULL', 'NULL', 'NULL'])
            writer.writerow([index, 'HINT', 'DONE', 'wa-v1', 'SIM', 'DONE', 'fixture',
                             10, 5, 1000, 999, 1, 10, 2, 5, 3, 'NULL'])
        replay = Path(__file__).resolve().parents[1] / 'tools' / 'coach_replay.py'
        result = subprocess.run([sys.executable, str(replay), '--task', 'lost'], text=True,
                                input=stream.getvalue(), capture_output=True)
        self.assertEqual(result.returncode, 2, result.stderr)
        report = json.loads(result.stdout)
        self.assertEqual(report['peakMicro'], 1000001)
        self.assertEqual(report['effective'], 1001)
        self.assertEqual(report['events'][0]['reason'], 'TIMEOUT')
        self.assertIsNone(report['events'][0]['actual_micro'])
