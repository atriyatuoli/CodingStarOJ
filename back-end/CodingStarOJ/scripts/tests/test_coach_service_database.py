"""Exercise the assignment handoff without modifying a running MySQL instance."""
import os
from pathlib import Path
import re
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import coach_service_database as migration

COACH = 'codingstar_coach'
ASSIGNMENT = 'codingstar_assignment'
COMBINED = migration.TABLES | migration.ASSIGNMENT_TABLES


class Grants:
    name = 'codingstar_coach'
    admin = 'migration'

    def __init__(self):
        self.tables = {COACH: set(COMBINED), ASSIGNMENT: set()}
        self.changes = []
        self.denials = []

    def execute(self, sql, username=None, password=None, expect_denied=False, select_database=True):
        if sql == 'SHOW GRANTS;':
            return '\n'.join(f"GRANT {migration.DML} ON `{self.name}`.`{table}` TO `{username}`@`%`"
                             for table in self.tables[username]).encode()
        if 'CREATE USER IF NOT EXISTS' in sql:
            return b''
        if sql.startswith('SELECT 1 FROM'):
            table = sql.split('`')[1]
            if expect_denied == (table in self.tables[username]):
                raise AssertionError('Unexpected table access')
            if expect_denied:
                self.denials.append(username)
            return b''
        operation, table, user = re.search(
            r"(GRANT|REVOKE) [A-Z, ]+ ON `codingstar_coach`\.`(\w+)` (?:TO|FROM) '(\w+)'@", sql).groups()
        self.changes.append((operation, user))
        if operation == 'GRANT':
            self.tables[user].add(table)
        else:
            self.tables[user].remove(table)
        return b''


@patch.dict(os.environ, dict(COACH_DB_USERNAME=COACH, ASSIGNMENT_DB_USERNAME=ASSIGNMENT,
                             COACH_DB_PASSWORD='c' * 24, ASSIGNMENT_DB_PASSWORD='a' * 24), clear=True)
class OwnershipTests(unittest.TestCase):
    def test_handoff_preserves_legacy_tables_and_can_be_replayed(self):
        db = Grants()
        migration.run(db, 'grant')
        self.assertEqual(db.changes, [('GRANT', ASSIGNMENT)] * 4 + [('REVOKE', COACH)] * 4)
        self.assertEqual(db.tables, {COACH: migration.TABLES, ASSIGNMENT: migration.ASSIGNMENT_TABLES})
        db.changes.clear()
        migration.run(db, 'grant')
        db.denials.clear()
        migration.run(db, 'verify')
        self.assertCountEqual(db.denials, [ASSIGNMENT, COACH])
        self.assertEqual(db.changes, [])

    def test_restore_before_legacy_restart_and_split_again(self):
        db = Grants()
        migration.run(db, 'grant')
        migration.run(db, 'restore-combined')
        self.assertEqual(db.tables, {COACH: COMBINED, ASSIGNMENT: set()})
        with self.assertRaises(RuntimeError):
            migration.run(db, 'verify')
        migration.run(db, 'grant')
        migration.run(db, 'rollback-grants')
        self.assertEqual(db.tables, {COACH: set(), ASSIGNMENT: set()})

    def test_unexpected_assignment_grant_aborts_before_coach_revocation(self):
        db = Grants()
        db.tables[ASSIGNMENT].add('oj_coach_session')
        with self.assertRaises(ValueError):
            migration.run(db, 'grant')
        self.assertEqual(db.changes, [])

    def test_verification_rejects_legacy_coach_access_without_repair(self):
        db = Grants()
        db.tables[ASSIGNMENT].update(migration.ASSIGNMENT_TABLES)
        with self.assertRaises(RuntimeError):
            migration.run(db, 'verify')
        self.assertEqual(db.changes, [])
