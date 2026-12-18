"""Private, invocation-scoped validated artifacts. Never expose these in stage events."""
import hashlib
import json
from threading import Lock

from .schemas import ValidationError


VERSION = 1
MAX_BYTES = 768 * 1024
STAGES = frozenset({"problem_draft", "statement_samples", "solution_plan", "validator",
                    "correctness_evidence", "primary_solutions", "independent_solutions", "test_plan"})


def _encode(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode()


def digest(value):
    return hashlib.sha256(_encode(value)).hexdigest()


class Checkpoint:
    def __init__(self, prior=None):
        self._lock = Lock()
        self._saved = {}
        self._prior = {}
        if isinstance(prior, dict) and type(prior.get("version")) is int and prior["version"] == VERSION:
            artifacts = prior.get("artifacts")
            if isinstance(artifacts, dict) and len(_encode(prior)) <= MAX_BYTES:
                self._prior = artifacts

    @property
    def resuming(self):
        return bool(self._prior)

    def restore(self, stage, key, validate):
        item = self._prior.get(stage)
        if not isinstance(item, dict) or item.get("input") != key:
            return None
        value = item.get("value")
        if item.get("output") != digest(value):
            return None
        try:
            return validate(value)
        except ValidationError:
            return None

    def save(self, stage, key, value):
        item = {"input": key, "output": digest(value), "value": value}
        with self._lock:
            if len(_encode({**self._saved, stage: item})) + 64 <= MAX_BYTES:
                self._saved[stage] = item

    def invalidate(self, stage):
        with self._lock:
            self._saved.pop(stage, None)

    def snapshot(self):
        with self._lock:
            return {"version": VERSION, "artifacts": dict(self._saved)}
