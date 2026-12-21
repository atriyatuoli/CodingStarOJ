from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
import subprocess
import sys

from codingstar_agent.coach_budget import CoachBudget


class CoachBudgetTests(unittest.TestCase):
    def test_exit_after_reservation_keeps_unknown_cost(self):
        with TemporaryDirectory() as root:
            path = Path(root) / 'budget.db'
            script = """import os, sys
from pathlib import Path
from codingstar_agent.coach_budget import CoachBudget
if CoachBudget(Path(sys.argv[1])).reserve('lost', 900000):
    os._exit(17)
"""
            process = subprocess.run([sys.executable, '-c', script, str(path)],
                                     cwd=Path(__file__).resolve().parents[1])
            self.assertEqual(process.returncode, 17)
            self.assertFalse(CoachBudget(path).reserve('lost', 0))
            self.assertFalse(CoachBudget(path).reserve('more', 100001))

    def test_unknown_holds_capacity_across_restart_and_only_first_settlement_counts(self):
        with TemporaryDirectory() as root:
            path = Path(root) / 'budget.db'
            with ThreadPoolExecutor(2) as workers:
                results = list(workers.map(lambda key: CoachBudget(path).reserve(key, 600000), ['a', 'b']))
            self.assertEqual(sum(results), 1)
            key = 'a' if results[0] else 'b'
            ledger = CoachBudget(path)
            self.assertFalse(ledger.reserve(key, 1))
            self.assertFalse(ledger.reserve('expensive', 400001))
            self.assertTrue(ledger.settle(key, 200000))
            self.assertFalse(ledger.settle(key, 0))
            self.assertFalse(ledger.reserve('expensive', 800001))
            self.assertTrue(ledger.reserve('fits', 800000))
