"""Shared model admission. Only Java knows which answers were delivered.

Never replenish on a model reply: a refusal or a revoked session may follow.
Without delivery receipts this conservative cumulative cap holds for every
rolling window. All monetary units are millionths of one yuan.
"""
from contextlib import closing, contextmanager
import sqlite3
from pathlib import Path


class CoachBudget:
    def __init__(self, path: Path):
        self.path = path

    @contextmanager
    def _transaction(self):
        self.path.parent.mkdir(parents=True, exist_ok=True)
        with closing(sqlite3.connect(self.path, timeout=1)) as db, db:
            db.execute("BEGIN IMMEDIATE")
            db.execute("""CREATE TABLE IF NOT EXISTS charges (
                request TEXT PRIMARY KEY, reserved INTEGER NOT NULL,
                actual INTEGER, created INTEGER NOT NULL DEFAULT (unixepoch())
            )""")
            yield db

    def reserve(self, request: str, maximum: int, *, cloud_model: str | None = None) -> bool:
        if type(maximum) is not int or not 0 <= maximum <= 1_000_000:
            return False
        with self._transaction() as db:
            if maximum:
                used, = db.execute("SELECT COALESCE(SUM(COALESCE(actual,reserved)),0) FROM charges").fetchone()
                if used + maximum > 1_000_000:
                    return False
            inserted = db.execute("INSERT OR IGNORE INTO charges(request,reserved) VALUES (?,?)",
                              (request, maximum)).rowcount == 1
            if inserted and cloud_model:
                # Same deduplication key across providers. Subscription cost stays unknown.
                db.execute('CREATE TABLE IF NOT EXISTS ollama_calls (request TEXT PRIMARY KEY, model TEXT NOT NULL)')
                db.execute('INSERT INTO ollama_calls VALUES (?,?)', (request, cloud_model))
            return inserted

    def settle(self, request: str, actual: int) -> bool:
        if type(actual) is not int or not 0 <= actual <= 1_000_000:
            return False
        with self._transaction() as db:
            return db.execute("""UPDATE charges SET actual=?
                                 WHERE request=? AND actual IS NULL AND reserved>=?""",
                              (actual, request, actual)).rowcount == 1
