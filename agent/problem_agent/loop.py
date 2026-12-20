"""One bounded exploration per task. No database lock is held during I/O to a tool."""
from contextlib import contextmanager
import json
import time
from uuid import uuid4

from .domain import Exploration, TaskEvent, TransitionDenied
from .infrastructure.external import ServiceError, Uncertain
from .tools import Denied, execute, validate


def configured_loop(agent):
    from .infrastructure.external import Connections, FunctionModel, Judge
    from .context import ContextBuilder
    from .knowledge.retrieval import Retriever
    cfg = Connections.load()
    try:
        retriever = Retriever.configured()
    except ValueError:
        retriever = None
    builder = ContextBuilder(retriever, agent.lessons())
    return AgentLoop(agent, FunctionModel(cfg, builder), Judge(cfg), retriever=retriever)


class AgentLoop:
    def __init__(self, agent, model=None, judge=None, *, role="explorer", clock=time.time, retriever=None):
        self.retriever = retriever
        self.agent, self.model, self.judge = agent, model, judge
        self.role, self.clock = role, clock

    @contextmanager
    def locked(self, task_id):
        store = self.agent.store
        with store.transaction() as cur:
            root_id, events = store.load(cur, self.agent.owner, task_id, lock=True)
            state = Exploration(task_id, root_id)
            for event in events:
                state.apply(event)

            def append(action, data=None):
                body = data or {}
                if state.drafting or action == "DRAFT_STARTED":
                    body = {**body, "_at_ms": int(self.clock() * 1000)}
                payload = body["source"] if action == "WRITE_PRIMARY" else json.dumps(body)
                event = TaskEvent(state.sequence + 1, action, payload)
                state.apply(event)
                cur.execute("INSERT INTO events (task_id, sequence, action, source) VALUES (%s,%s,%s,%s)",
                            (task_id, event.sequence, action, payload))

            yield cur, state, append

    def control(self, task_id, command):
        with self.locked(task_id) as (_, state, append):
            if state.phase != "EXPLORING" and not (state.drafting and state.phase == "AUTHORING"):
                raise TransitionDenied(state.snapshot())
            if command == "cancel" and state.status != "CANCELLED":
                append("CANCELLED")
            elif command == "pause" and state.status == "RUNNING":
                append("PAUSED")
            elif command == "resume" and state.status == "PAUSED":
                append("RESUMED")
            elif (command, state.status) not in {("pause", "PAUSED"), ("resume", "RUNNING"),
                                                ("cancel", "CANCELLED")}:
                raise TransitionDenied(state.snapshot())
            return state.snapshot()

    def review(self, task_id):
        with self.locked(task_id) as (cur, state, _):
            if state.status not in ("WAITING_HUMAN_REVIEW", "APPROVED"):
                raise TransitionDenied(state.snapshot())
            cur.execute("SELECT requirement FROM tasks WHERE id=%s", (task_id,))
            return dict(state=state.snapshot(), requirement=cur.fetchone()[0],
                        std=state.source, **state.spec, **state.article)

    def decide_review(self, task_id, version, decision, reason=""):
        if (decision not in ("approve", "return") or (decision == "return" and not reason.strip())
                or len(reason) > 1000 or type(version) is not int):
            raise ValueError("Invalid review")
        with self.locked(task_id) as (_, state, append):
            if state.status != "WAITING_HUMAN_REVIEW" or version != state.version:
                raise TransitionDenied(state.snapshot())
            append("DRAFT_APPROVED" if decision == "approve" else "CHANGES_REQUESTED",
                   {"version": version, "reason": reason})
            return state.snapshot()

    def reserve(self, task_id, limits, *, draft=False):
        with self.locked(task_id) as (cur, state, append):
            if self.role != "explorer":
                raise Denied("TOOL_FORBIDDEN")
            if draft != state.drafting and (state.limits or state.source):
                raise TransitionDenied(state.snapshot())
            if state.status != "RUNNING" or state.phase not in ("EXPLORING", "AUTHORING"):
                return state, None
            if state.pending:
                # No remote result lookup exists for these APIs. Never resend an orphan.
                if self.clock() >= state.expires:
                    append("UNCERTAIN")
                return state, None
            if not state.limits:
                append("DRAFT_STARTED" if draft else "STARTED", limits)
            b = state.limits
            if (state.tools >= b["max_tool_calls"] or
                    state.call is None and (state.models >= b["max_model_calls"]
                                            or state.tokens >= b["max_reported_tokens"])):
                append("BUDGET_EXHAUSTED")
                return state, None
            cur.execute("SELECT requirement FROM tasks WHERE id=%s", (task_id,))
            requirement = cur.fetchone()[0]
            append("MODEL_REQUEST" if state.call is None else "TOOL_REQUEST",
                   {"request_id": uuid4().hex, "expires": self.clock() + 100})
            return state, requirement

    def settle(self, task_id, request_id, action, data):
        with self.locked(task_id) as (_, state, append):
            if not request_id or request_id != state.pending or state.status not in ("RUNNING", "PAUSED"):
                return False
            append(action, data)
            return True

    def generate(self, task_id):
        return self.run(task_id, draft=True, max_model_calls=20, max_tool_calls=20, max_reported_tokens=80000)

    def run(self, task_id, *, max_model_calls=8, max_tool_calls=8, max_reported_tokens=24000, draft=False):
        limits = {"max_model_calls": max_model_calls, "max_tool_calls": max_tool_calls,
                  "max_reported_tokens": max_reported_tokens}
        if any(type(x) is not int or x < 0 for x in limits.values()):
            raise ValueError("Invalid budget")
        while True:
            state, requirement = self.reserve(task_id, limits, draft=draft)
            if requirement is None:
                return state.snapshot()
            try:
                if state.call is None:
                    data = self.model.decide(state, requirement, state.pending)
                    action = "MODEL_RESULT"
                else:
                    name, args = validate(state, state.call, self.role)
                    action, data = execute(name, args, state, self.judge, state.pending, self.retriever)
            except Denied as err:
                action, data = "TOOL_DENIED", {"feedback": str(err)}
            except ServiceError as err:
                action = "MODEL_FAILURE" if state.call is None else "JUDGE_FAILURE"
                data = {"feedback": str(err)}
            except (Uncertain, TimeoutError):
                action, data = "UNCERTAIN", {}
            if not self.settle(task_id, state.pending, action, data):
                return self.agent.show(task_id)
