import asyncio
from dataclasses import replace
import json
import os
import socket
import unittest
from unittest.mock import patch
from uuid import uuid4

import aiohttp
import uvicorn

from problem_agent.api import create_app
from problem_agent.config import MYSQL_DIR, SERVICE_FILE, Settings
from problem_agent.domain import TaskEvent, replay
from problem_agent.infrastructure.mysql import TaskStore
from problem_agent.infrastructure.notifications import Notifications
from problem_agent.loop import AgentLoop


class ReplayTests(unittest.TestCase):
    def test_each_event_gets_an_independent_redacted_snapshot(self):
        events = [TaskEvent(1, "CREATE", None), TaskEvent(2, "WRITE_PRIMARY", "private")]
        first, last = replay("task", "root", events)
        self.assertNotIn("private", json.dumps(last))
        self.assertNotIn("primary_digest", first["candidate"])
        self.assertEqual(first["next_required"], "primary_solution")
        self.assertEqual(last["next_required"], "execution_check")
        with self.assertRaises(RuntimeError):
            replay("task", "root", [events[1]])


@unittest.skipUnless((MYSQL_DIR / ".env").exists() or os.getenv("PROBLEM_MYSQL_HOST"),
                     "requires isolated MySQL test schema")
class TaskHttpTests(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.enterContext(patch.dict(os.environ, PROBLEM_MYSQL_TEST="1"))
        self.store = await asyncio.to_thread(TaskStore)
        self.assertEqual(self.store.config["database"], "problem_agent_test")
        self.key = uuid4().hex
        self.addCleanup(self.cleanup_rows)
        self.settings = Settings("t" * 48, "redis://127.0.0.1:1", "http://127.0.0.1:1", "fixture",
                                 namespace="problem-agent:test")
        self.client = await self.enterAsyncContext(aiohttp.ClientSession(
            timeout=aiohttp.ClientTimeout(total=12)))

    def cleanup_rows(self):
        with self.store.transaction() as cur:
            cur.execute("DELETE e FROM events e JOIN tasks t ON e.task_id=t.id WHERE t.request_key=%s",
                        (self.key,))
            cur.execute("DELETE FROM tasks WHERE request_key=%s", (self.key,))

    async def start(self, **options):
        sock = socket.socket()
        sock.bind(("127.0.0.1", 0))
        self.url = f"http://127.0.0.1:{sock.getsockname()[1]}"
        self.headers = {"Authorization": "Bearer " + self.settings.api_token, "X-Teacher-Id": "11",
                        "Idempotency-Key": self.key}
        server = uvicorn.Server(uvicorn.Config(create_app(self.settings, self.store, **options),
                                log_level="error", access_log=False, timeout_graceful_shutdown=5))
        task = asyncio.create_task(server.serve(sockets=[sock]))

        async def stop():
            server.should_exit = True
            await asyncio.wait_for(task, 10)
            sock.close()

        self.addAsyncCleanup(stop)
        async with asyncio.timeout(5):
            while not server.started:
                if task.done():
                    await task
                await asyncio.sleep(0.01)

    async def request(self, method, path, status=200, body=None, **headers):
        async with self.client.request(method, self.url + path, headers=self.headers | headers,
                                       json=body) as response:
            self.assertEqual(response.status, status)
            data = await response.json()
            self.assertNotIn("private requirement", str(data))
            self.assertNotIn("#include", str(data))
            return data

    async def test_owner_scope_idempotency_and_invalid_transition(self):
        await self.start()
        post = ("POST", "/v1/tasks")
        body = {"requirement": "private requirement"}
        await self.request(*post, 401, body, Authorization="invalid")
        await self.request(*post, 422, body | {"owner": "12"})
        one = await self.request(*post, body=body)
        self.assertEqual(one, await self.request(*post, body=body))
        await self.request(*post, 409, {"requirement": "other"})
        other = {"X-Teacher-Id": "12"}
        two = await self.request(*post, body=body, **other)
        self.assertNotEqual(one["task_id"], two["task_id"])
        path = "/v1/tasks/" + one["task_id"]
        for method, suffix in [("GET", ""), ("GET", "/events"), ("POST", "/write"), ("POST", "/verify")]:
            await self.request(method, path + suffix, 404, **other)
        await self.request("POST", path + "/verify", 409)
        self.assertEqual(await self.request("GET", path), one)
        await self.request("GET", path + "/events", 409, **{"Last-Event-ID": "5"})
        await self.request("GET", path + "/events", 400, **{"Last-Event-ID": "-1"})

    async def test_http_exploration_and_controls(self):
        from test_problem_agent_loop import fixture

        model, judge = fixture()
        await self.start(loop_factory=lambda agent: AgentLoop(agent, model, judge))
        first = await self.request("POST", "/v1/tasks", body={"requirement": "prefix"})
        path = "/v1/tasks/" + first["task_id"]
        for suffix in ("/explore", "/control/cancel"):
            await self.request("POST", path + suffix, 404, **{"X-Teacher-Id": "12"})
        await self.request("POST", path + "/control/pause")
        self.assertEqual((await self.request("POST", path + "/explore"))["status"], "PAUSED")
        self.assertFalse(model.mock_calls)
        await self.request("POST", path + "/control/resume")
        done = await self.request("POST", path + "/explore")
        self.assertEqual(done["candidate"]["phase"], "MODEL")
        self.assertEqual(await self.request("GET", path), done)
        await self.request("POST", path + "/control/cancel", 409)

    async def test_first_review_repair_and_approval(self):
        from unittest.mock import Mock
        from test_problem_agent_loop import decision

        model, judge = Mock(), Mock()
        def std(source):
            return decision("propose_std", source=source, input_domain="n >= 1", objective="sum",
                            sample_input="2\n3 4\n", sample_output="7")
        statement = decision("write_statement", title="Sum", statement="private statement",
                             input_format="n and array", output_format="sum", editorial="add",
                             proof="induction", complexity="O(n)")
        def attempt(source):
            return [std(source), decision("compile"), decision("run")]
        model.decide.side_effect = [statement, *attempt("bad"), *attempt("first"), statement,
                                   *attempt("second"), statement]
        judge.compile.return_value = ("COMPILED", {"program": {"artifact": "private binary"}})
        passed = ("SAMPLE_PASSED", {"answer": "7"})
        judge.sample.side_effect = [("WRONG_ANSWER", {"feedback": "mismatch"}), passed, passed]
        await self.start(loop_factory=lambda agent: AgentLoop(agent, model, judge))
        task = await self.request("POST", "/v1/tasks", body={"requirement": "sum"})
        path = "/v1/tasks/" + task["task_id"]
        await self.request("GET", path + "/review", 409)
        first = await self.request("POST", path + "/generate")
        self.assertEqual(first["status"], "WAITING_HUMAN_REVIEW")
        self.assertEqual(first["missing"], ["human_review"])
        self.assertNotIn("private", str(first))
        self.assertEqual(first["evaluation"]["sample"], "PASS")
        self.assertEqual(first["evaluation"]["semantic_equivalence"], "NOT_CHECKED")
        self.assertEqual(judge.sample.call_count, 2)
        self.assertEqual(judge.sample.call_args.args[-2:], ("2\n3 4\n", "7"))
        self.assertEqual(await self.request("POST", path + "/generate"), first)
        await self.request("POST", path + "/explore", 409)
        review = path + "/review"
        other = {"X-Teacher-Id": "12"}
        v = first["candidate"]["version"]
        approve = {"decision": "approve", "version": v}
        await self.request("GET", review, 404, **other)
        await self.request("GET", path + "/timeline", 404, **other)
        trace = await self.request("GET", path + "/timeline")
        self.assertEqual(trace["state"], first)
        self.assertEqual(trace["events"][-1]["summary"], first["progress"]["summary"])
        self.assertNotIn("private", str(trace))
        self.assertEqual([row["sequence"] for row in trace["events"]], list(range(1, first["sequence"]+1)))
        failed = next(row for row in trace["events"] if row["event"] == "WRONG_ANSWER")
        self.assertIn("elapsed_ms", failed)
        self.assertEqual(sum(row.get("tokens", 0) for row in trace["events"]), first["budget"]["reported_tokens"])
        await self.request("POST", review, 404, approve, **other)
        self.assertEqual((await self.request("GET", review))["std"], "first")
        change = {"decision": "return", "version": v}
        await self.request("POST", review, 422, change)
        back = await self.request("POST", review, body=change | {"reason": "clarify limits"})
        self.assertFalse(back["compiled"] or back["sample_passed"])
        await self.request("GET", review, 409)
        second = await self.request("POST", path + "/generate")
        self.assertEqual(model.decide.call_args.args[0].revision_note, "clarify limits")
        self.assertEqual((await self.request("GET", review))["std"], "second")
        await self.request("POST", review, 409, approve)
        approve["version"] = second["candidate"]["version"]
        done = await self.request("POST", review, body=approve)
        self.assertNotIn("clarify limits", str(await self.request("GET", path + "/timeline")))
        self.assertEqual(done["status"], "APPROVED")
        self.assertIsNone(done["next_required"])
        self.assertEqual(await self.request("POST", path + "/generate"), done)
        await self.request("POST", review, 409, approve)
        self.assertEqual(model.decide.call_count, 12)
        self.assertEqual(judge.compile.call_count, 3)

    async def read_progress(self, stream):
        async for line in stream.content:
            if line.startswith(b"id: "):
                seq = int(line[4:])
                self.assertEqual(await stream.content.readline(), b"event: progress\n")
                data = json.loads((await stream.content.readline())[6:])
                self.assertEqual(seq, data["sequence"])
                return data
        self.fail("progress stream closed")

    async def exercise_sse(self):
        await self.start()
        state = await self.request("POST", "/v1/tasks", body={"requirement": "private requirement"})
        path = "/v1/tasks/" + state["task_id"]
        url = self.url + path + "/events"
        async with self.client.get(url, headers=self.headers) as stream:
            self.assertEqual(stream.content_type, "text/event-stream")
            self.assertEqual(await self.read_progress(stream), state)
            written = await self.request("POST", path + "/write")
            self.assertEqual(await self.read_progress(stream), written)
        self.assertEqual(await self.request("POST", path + "/write"), written)
        async with self.client.get(url, headers=self.headers | {"Last-Event-ID": "1"}) as stream:
            self.assertEqual(await self.read_progress(stream), written)
        return await self.request("GET", "/health")

    async def test_sse_with_unavailable_optional_services(self):
        self.assertEqual(await self.exercise_sse(), {"mysql": True, "redis": False, "milvus": False})

    @unittest.skipUnless(SERVICE_FILE.exists() or os.getenv("PROBLEM_API_TOKEN"),
                         "requires provisioned development services")
    async def test_sse_with_real_dependencies(self):
        self.settings = replace(Settings.load(), api_token="t" * 48)
        bus = Notifications(self.settings)
        self.addAsyncCleanup(bus.redis.aclose)
        self.assertEqual(bus.prefix, "problem-agent:test:events:")
        async with bus.subscribe(self.key) as channel:
            self.assertIsNotNone(channel)
            async with asyncio.timeout(5):
                self.assertEqual((await channel.get_message(timeout=2))["type"], "subscribe")
                await bus.publish(self.key, 2)
                self.assertEqual((await channel.get_message(timeout=2))["data"], b"2")
        self.assertEqual(await self.exercise_sse(), {"mysql": True, "redis": True, "milvus": True})
