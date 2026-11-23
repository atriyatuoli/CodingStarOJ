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


HEADERS = ('X-AI-Protocol', 'X-AI-Task', 'X-AI-Attempt', 'X-AI-Request', 'X-AI-Deadline-Ms')


@dataclass
class Invocation:
    headers: dict[str, str]
    deadline: float
    model_calls: int = 0
    _lock: Lock = field(default_factory=Lock, repr=False)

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
