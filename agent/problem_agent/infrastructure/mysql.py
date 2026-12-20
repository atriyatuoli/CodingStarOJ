from contextlib import closing, contextmanager
from uuid import uuid4

import pymysql

from ..config import mysql_config
from ..domain import RequestConflict, TaskEvent


class TaskStore:
    def __init__(self):
        self.config = mysql_config()
        with self.transaction() as cur:
            cur.execute("""
                CREATE TABLE IF NOT EXISTS tasks (
                    id CHAR(32) PRIMARY KEY,
                    owner VARBINARY(64) NOT NULL DEFAULT '',
                    request_key VARBINARY(512) NOT NULL,
                    UNIQUE KEY owner_request(owner, request_key),
                    requirement MEDIUMTEXT NOT NULL,
                    root_id CHAR(32) UNIQUE NOT NULL
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin
            """)
            # Upgrade the original single-user CLI schema without reassigning its rows.
            cur.execute("SHOW COLUMNS FROM tasks LIKE 'owner'")
            if not cur.fetchone():
                cur.execute("""ALTER TABLE tasks ADD COLUMN owner VARBINARY(64) NOT NULL DEFAULT '',
                               DROP INDEX request_key, ADD UNIQUE KEY owner_request(owner, request_key)""")
            cur.execute("""
                CREATE TABLE IF NOT EXISTS events (
                    task_id CHAR(32) NOT NULL,
                    sequence BIGINT UNSIGNED NOT NULL,
                    action VARCHAR(64) NOT NULL,
                    source MEDIUMTEXT,
                    PRIMARY KEY (task_id, sequence),
                    FOREIGN KEY (task_id) REFERENCES tasks(id)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin
            """)

    @contextmanager
    def transaction(self):
        with closing(pymysql.connect(**self.config)) as db, db.cursor() as cur:
            try:
                yield cur
                db.commit()
            except Exception:
                db.rollback()
                raise

    @staticmethod
    def create(cur, owner, request_key, requirement):
        proposed = uuid4().hex
        cur.execute("""INSERT INTO tasks (id, owner, request_key, requirement, root_id)
                       VALUES (%s,%s,%s,%s,%s) ON DUPLICATE KEY UPDATE id=id""",
                    (proposed, owner, request_key, requirement, uuid4().hex))
        cur.execute("SELECT id, requirement FROM tasks WHERE owner=%s AND request_key=%s FOR UPDATE",
                    (owner, request_key))
        task_id, original = cur.fetchone()
        if original != requirement:
            raise RequestConflict()
        if task_id == proposed:
            cur.execute("INSERT INTO events (task_id, sequence, action) VALUES (%s,1,'CREATE')",
                        (task_id,))
        return task_id

    @staticmethod
    def load(cur, owner, task_id, *, lock=False):
        cur.execute("SELECT root_id FROM tasks WHERE id=%s AND owner=%s" + (" FOR UPDATE" if lock else ""),
                    (task_id, owner))
        row = cur.fetchone()
        if not row:
            raise KeyError(task_id)
        cur.execute("SELECT sequence, action, source FROM events WHERE task_id=%s ORDER BY sequence",
                    (task_id,))
        return row[0], [TaskEvent(*event) for event in cur.fetchall()]

    @staticmethod
    def write_primary(cur, task_id, sequence, source):
        cur.execute("INSERT INTO events (task_id, sequence, action, source) VALUES (%s,%s,'WRITE_PRIMARY',%s)",
                    (task_id, sequence, source))

    def check(self):
        with self.transaction() as cur:
            cur.execute("SELECT 1 FROM tasks LIMIT 0")
        return True
