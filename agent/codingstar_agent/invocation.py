"""Ephemeral request identity and a monotonic deadline; business tasks remain owned by Java."""
from __future__ import annotations

from contextvars import ContextVar
from dataclasses import dataclass, field
import re
from threading import Lock
import time
from typing import Mapping
from uuid import UUID

from .schemas import ValidationError
from .checkpoint import Checkpoint


HEADERS = ('X-AI-Protocol', 'X-AI-Task', 'X-AI-Attempt', 'X-AI-Request', 'X-AI-Deadline-Ms')


@dataclass
class Invocation:
    headers: dict[str, str]
    deadline: float
    model_calls: int = 0
    _lock: Lock = field(default_factory=Lock, repr=False)
    _stages: list[dict] = field(default_factory=list, init=False, repr=False)
    checkpoint: Checkpoint | None = field(default=None, init=False, repr=False)
    model_limit: int = field(default=64, init=False)
    generator: bool = field(default=False, init=False)
    sandbox_review: bool = field(default=False, init=False)
    draft_only: bool = field(default=False, init=False)
    approved_draft: dict | None = field(default=None, init=False, repr=False)
    test_retry: str | None = field(default=None, init=False)

    def reused(self, stage):
        self._append(dict(stage=stage, startedMs=time.time_ns() // 1_000_000, durationMs=0, status="REUSED"))

    def start_stage(self, stage: str, started_ms: int):
        if self.headers["X-AI-Task"].startswith("apg_"):
            self._append(dict(stage=stage, startedMs=started_ms, durationMs=0, status="STARTED"))

    def finish_stage(self, stage: str, started_ms: int, duration_ms: int, success: bool, details: dict):
        if not self.headers["X-AI-Task"].startswith("apg_"):
            return
        record = dict(stage=stage, startedMs=started_ms, durationMs=duration_ms,
                      status="COMPLETED" if success else "FAILED")
        if success and stage == "review" and details.get("changesRequested"):
            record["status"] = "CHANGES_REQUESTED"
            record["repairTargets"] = list(details.get("repairTargets", []))
        if not success:
            record["rule"] = details.get("rule", "STAGE_FAILED")
            sample = re.fullmatch(r"problem\.samples\[([0-4])\]\.inputData", details.get("location", ""))
            if sample:
                record["sample"] = int(sample[1]) + 1
                for key in ("line", "expectedTokens", "actualTokens"):
                    if key in details:
                        record[key] = details[key]
        self._append(record)

    def _append(self, record):
        with self._lock:
            if len(self._stages) < 128:
                record["eventIndex"] = len(self._stages) + 1
                self._stages.append(record)

    def stage_snapshot(self):
        with self._lock:
            return list(self._stages)

    @classmethod
    def from_headers(cls, headers: Mapping[str, str], required: bool = False) -> Invocation | None:
        values = {name: headers.get(name, '') for name in HEADERS}
        if not any(values.values()) and not required:
            return None
        try:
            if values['X-AI-Protocol'] != '1':
                raise ValueError()
            if not re.fullmatch(r'(?:tcg|apg|coach)_[A-Za-z0-9_-]{1,59}', values['X-AI-Task']):
                raise ValueError()
            if not re.fullmatch(r'[1-9][0-9]{0,8}', values['X-AI-Attempt']):
                raise ValueError()
            if str(UUID(values['X-AI-Request'])) != values['X-AI-Request']:
                raise ValueError()
            if not re.fullmatch(r'[0-9]{13}', values['X-AI-Deadline-Ms']):
                raise ValueError()
            remaining = (int(values['X-AI-Deadline-Ms']) - time.time() * 1000) / 1000
            if remaining > 7200:
                raise ValueError()
        except ValueError:
            raise ValidationError('invalid AI invocation context') from None
        return cls(values, time.monotonic() + remaining)

    def remaining(self) -> float:
        return self.deadline - time.monotonic()

    def started_model(self) -> None:
        with self._lock:
            self.model_calls += 1


current_invocation: ContextVar[Invocation | None] = ContextVar('ai_invocation', default=None)


def workflow_deadline(started: float, duration: float) -> float:
    invocation = current_invocation.get()
    return started + min(duration, invocation.remaining()) if invocation else started + duration
