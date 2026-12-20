"""Pure event projection. Private payloads never go into progress snapshots."""
from dataclasses import dataclass, field
from hashlib import sha256
import json

from .tools import TOOLS, available


class RequestConflict(Exception):
    pass


class TransitionDenied(Exception):
    def __init__(self, state):
        super().__init__("TRANSITION_DENIED")
        self.state = state


@dataclass(frozen=True)
class TaskEvent:
    sequence: int
    action: str
    source: str | None = field(repr=False)


@dataclass
class Exploration:
    task_id: str
    root_id: str
    sequence: int = 0
    version: int = 1
    status: str = "RUNNING"
    phase: str = "EXPLORING"
    source: str = field(default="", repr=False)
    program: dict | None = field(default=None, repr=False)
    feedback: str = field(default="", repr=False)
    passed: bool = False
    needs_repair: bool = False
    call: dict | None = field(default=None, repr=False)
    pending: str | None = None
    expires: float = 0
    limits: dict = field(default_factory=dict)
    models: int = 0
    tools: int = 0
    tokens: int = 0
    last_action: str = ""
    last_result: str = ""
    references: list[str] = field(default_factory=list)
    passive: tuple | None = None
    searches: int = 0
    search_mode: str = ""
    drafting: bool = False
    spec: dict = field(default_factory=dict, repr=False)
    article: dict = field(default_factory=dict, repr=False)
    revision_note: str = field(default="", repr=False)
    previous: dict = field(default_factory=dict, repr=False)
    compile_check: str = "NOT_CHECKED"
    sample_check: str = "NOT_CHECKED"
    progress: dict = field(default_factory=dict)
    request_start_ms: int | None = None

    def apply(self, event):
        action = event.action
        if event.sequence != self.sequence + 1 or (self.sequence == 0) != (action == "CREATE"):
            raise RuntimeError("Invalid task sequence")
        request_id = self.pending
        if action == "WRITE_PRIMARY":
            if not event.source or self.source and not self.pending:
                raise RuntimeError("Invalid source event")
            self.source = event.source
            self.version += 1
            self.program, self.passed, self.feedback = None, False, ""
            self.needs_repair = False
            self.call, self.pending = None, None
            self.last_result = action
        elif action != "CREATE":
            data = json.loads(event.source)
            at = data.pop("_at_ms", None) if isinstance(data, dict) else None
            self._apply_runtime(action, data)
            if self.drafting:
                from .progress import describe
                self.progress = describe(self, action, data, at, request_id)
                if action in ("MODEL_REQUEST", "TOOL_REQUEST"):
                    self.request_start_ms = at
                elif not self.pending:
                    self.request_start_ms = None
        self.sequence, self.last_action = event.sequence, action

    def _apply_runtime(self, action, data):
        if action == "DRAFT_STARTED":
            self.drafting = True
            self.limits = data
        elif action == "CHANGES_REQUESTED":
            self.previous = {**self.article, **self.spec, "source": self.source}
            self.revision_note = data["reason"]
            self.status, self.phase = "RUNNING", "EXPLORING"
            self.article, self.spec, self.source = {}, {}, ""
            self.passed, self.program, self.needs_repair = False, None, False
            self.compile_check = self.sample_check = "NOT_CHECKED"
            self.last_result = action
        elif action == "DRAFT_APPROVED":
            self.status, self.phase = "APPROVED", "APPROVED"
        elif action == "KNOWLEDGE_SEARCHED":
            self.pending = self.call = None
            self.searches += 1
            self.search_mode = data["mode"]
            self.references = list(dict.fromkeys([*data["ids"], *self.references]))[:5]
        elif action == "LESSON_APPROVED":
            if self.phase != "MODEL":
                raise RuntimeError("Invalid lesson approval")
        elif action == "STARTED":
            self.limits = data
        elif action in ("MODEL_REQUEST", "TOOL_REQUEST"):
            self.pending = data["request_id"]
            self.expires = data["expires"]
            if action == "MODEL_REQUEST":
                self.models += 1
            else:
                self.tools += 1
        elif action in ("PAUSED", "RESUMED", "CANCELLED", "BUDGET_EXHAUSTED", "UNCERTAIN"):
            self.status = "RUNNING" if action == "RESUMED" else action
            if action == "CANCELLED":
                self.pending = None
        elif action == "MODEL_RESULT":
            if "passive" in data:
                ids, mode = data["passive"]
                self.passive = (ids, mode)
                self.search_mode = mode
            self.pending = None
            self.call = data["call"]
            self.tokens += data["tokens"]
        else:
            self.pending = self.call = None
            self.feedback = data.get("feedback", "")
            self.last_result = action
            if action == "STD_PROPOSED":
                self.source = data["source"]
                self.spec = {k: v for k, v in data.items() if k != "source"}
                self.compile_check = self.sample_check = "NOT_CHECKED"
                self.version += 1
                self.program, self.passed, self.needs_repair = None, False, False
                self.previous = {}
            elif action == "DRAFT_SUBMITTED":
                if not (self.drafting and self.phase == "AUTHORING" and self.passed and self.program):
                    raise RuntimeError("Unverified draft")
                self.article = data
                self.status = self.phase = "WAITING_HUMAN_REVIEW"
            elif action == "COMPILED":
                self.compile_check = "PASS"
                self.program, self.passed = data["program"], False
            elif action == "COMPILE_ERROR":
                self.compile_check = "FAIL"
                self.program, self.passed = None, False
                self.needs_repair = True
            elif action in ("WRONG_ANSWER", "RUN_ERROR", "SAMPLE_PASSED"):
                self.passed = action == "SAMPLE_PASSED"
                self.sample_check = "PASS" if self.passed else "FAIL"
                self.needs_repair = not self.passed
                if self.drafting and self.passed:
                    if not self.program or data["answer"] != self.spec["sample_output"].strip():
                        raise RuntimeError("Inconsistent sample")
                    self.phase = "AUTHORING"
            elif action == "MODEL_READY" and self.passed:
                self.phase = "MODEL"
            elif action in ("MODEL_FAILURE", "JUDGE_FAILURE"):
                self.status = "PAUSED"
            elif action not in ("TOOL_DENIED", "READ_PRIMARY"):
                raise RuntimeError("Unexpected task event")

    def snapshot(self):
        candidate = {"id": self.root_id, "parent_id": None, "phase": self.phase, "version": self.version}
        missing = ["math_spec", "statement", "samples"]
        if not self.passed:
            missing.insert(0, "execution_check")
        if self.source:
            candidate["primary_digest"] = sha256(self.source.encode()).hexdigest()
        else:
            missing.insert(0, "primary_solution")
        result = {
            "task_id": self.task_id, "status": self.status, "candidate": candidate,
            "sequence": self.sequence, "last_action": self.last_action, "missing": missing,
            "next_required": missing[0],
            "allowed_actions": ["write"] if not self.source and self.status == "RUNNING" else [],
        }
        if self.limits:
            name = self.call.get("name") if self.call else None
            result.update(
                allowed_actions=[] if self.pending else available(self),
                budget={**self.limits, "model_calls": self.models, "tool_calls": self.tools,
                        "reported_tokens": self.tokens},
                pending_request=self.pending, last_result=self.last_result,
                selected_tool=name if isinstance(name, str) and name in TOOLS else None,
                compiled=bool(self.program), sample_passed=self.passed,
                retrieval={"active_calls": self.searches, "mode": self.search_mode,
                           "count": len(set(self.references + (self.passive[0] if self.passive else [])))},
            )
        if self.drafting:
            result["progress"] = self.progress
            missing = []
            if not self.source:
                missing.extend(["primary_solution", "math_spec", "sample"])
            if not self.program:
                missing.append("compile")
            if not self.passed:
                missing.append("execution_check")
            if not self.article:
                missing.append("statement")
            if self.status != "APPROVED":
                missing.append("human_review")
            result.update(missing=missing, next_required=missing[0] if missing else None,
                          evaluation={
                              "compile": self.compile_check, "sample": self.sample_check,
                              "statement_fields": "PASS" if self.article else "NOT_CHECKED",
                              "semantic_equivalence": "NOT_CHECKED", "difficulty": "NOT_CHECKED"})
            if self.status == "WAITING_HUMAN_REVIEW":
                result["allowed_actions"] = ["approve", "return"]
        return result


def replay(task_id: str, root_id: str, events: list[TaskEvent]) -> list[dict]:
    state = Exploration(task_id, root_id)
    snapshots = []
    for event in events:
        state.apply(event)
        snapshots.append(state.snapshot())
    if not snapshots:
        raise RuntimeError("Missing creation event")
    return snapshots
