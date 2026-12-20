from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path
import subprocess
import sys
import os
from uuid import uuid4
import unittest
from unittest.mock import patch

from codingstar_agent.problem_agent import ProblemAgent, RequestConflict, MYSQL_DIR


@unittest.skipUnless((MYSQL_DIR / ".env").exists() or os.getenv("PROBLEM_MYSQL_HOST"),
                     "requires the problem agent MySQL test schema")
class ProblemAgentTests(unittest.TestCase):
    def setUp(self):
        self.enterContext(patch.dict(os.environ, PROBLEM_MYSQL_TEST="1"))
        self.key = uuid4().hex
        self.agent = ProblemAgent()
        self.assertEqual(self.agent.store.config["database"], "problem_agent_test")
        self.addCleanup(self.cleanup_task)

    def cleanup_task(self):
        with self.agent.store.transaction() as cur:
            cur.execute("DELETE e FROM events e JOIN tasks t ON e.task_id=t.id WHERE t.request_key=%s",
                        (self.key,))
            cur.execute("DELETE FROM tasks WHERE request_key=%s", (self.key,))

    def test_creation_rolls_back_if_replay_fails(self):
        with patch.object(self.agent, "_replay", side_effect=RuntimeError("stop")):
            with self.assertRaises(RuntimeError):
                self.agent.create(self.key, "前缀和")
        created = ProblemAgent().create(self.key, "排序")
        self.assertEqual(created["sequence"], 1)

    def test_concurrent_retries_share_one_root_and_one_write(self):
        with ThreadPoolExecutor(max_workers=4) as pool:
            tasks = list(pool.map(lambda _: self.agent.create(self.key, "前缀和"), range(8)))
            self.assertTrue(all(task == tasks[0] for task in tasks))
            task_id = tasks[0]["task_id"]
            writes = list(pool.map(lambda _: self.agent.write_scripted(task_id), range(8)))
        self.assertTrue(all(item == writes[0] for item in writes))
        self.assertEqual(writes[0]["sequence"], 2)
        self.assertEqual(self.agent.create(self.key, "前缀和"), writes[0])
        with self.assertRaises(RequestConflict):
            ProblemAgent().create(self.key, "排序")
        self.assertEqual(self.agent.show(task_id), writes[0])

    def cli(self, *args, expected=0):
        result = subprocess.run(
            [sys.executable, "-X", "utf8", "-m", "codingstar_agent.problem_agent", *args],
            cwd=Path(__file__).resolve().parents[1],
            capture_output=True, encoding="utf-8", timeout=15,
        )
        self.assertEqual(result.returncode, expected, result.stderr or result.stdout)
        self.assertNotIn("#include", result.stdout)
        return json.loads(result.stdout)

    def test_replay_across_processes(self):
        created = self.cli("create", self.key, "前缀和")
        task_id = created["task_id"]
        self.assertEqual(created["sequence"], 1)
        self.assertEqual(created["status"], "RUNNING")
        self.assertIsNone(created["candidate"]["parent_id"])
        self.assertIn("primary_solution", created["missing"])
        written = self.cli("write", task_id)
        self.assertEqual(written["candidate"]["id"], created["candidate"]["id"])
        self.assertEqual(written["candidate"]["phase"], "EXPLORING")
        self.assertEqual(written["candidate"]["version"], 2)
        self.assertEqual(written["next_required"], "execution_check")
        self.assertEqual(len(written["candidate"]["primary_digest"]), 64)
        self.assertEqual(written["last_action"], "WRITE_PRIMARY")
        self.assertEqual(written["sequence"], 2)
        self.assertNotIn("primary_solution", written["missing"])
        self.assertIn("statement", written["missing"])
        denied = self.cli("verify", task_id, expected=2)
        self.assertEqual(denied["error"], "TRANSITION_DENIED")
        self.assertEqual(denied["state"], written)
        self.assertEqual(self.cli("show", task_id), written)
        self.assertEqual(self.cli("create", self.key, "排序", expected=2)["error"],
                         "REQUEST_CONFLICT")

    def test_replay_preserves_source_when_script_changes(self):
        task_id = self.agent.create(self.key, "前缀和")["task_id"]
        with patch("problem_agent.runtime.SCRIPTED_PRIMARY", "private fixture v1"):
            written = self.agent.write_scripted(task_id)
        self.assertEqual(self.cli("show", task_id), written)
        self.assertNotIn("private fixture", json.dumps(written))

    def test_invalid_request_and_unknown_task(self):
        with self.assertRaises(ValueError):
            self.agent.create("k", "  ")
        self.assertEqual(self.cli("show", "unknown", expected=2)["error"], "TASK_NOT_FOUND")
