"""Offline four-owner MySQL grants and rollback to the core-hosted problem owner. Never prints secrets."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess

from submission_service_database import SubmissionDatabase, SUBMISSION_TABLES
from user_service_database import TABLES, required, load_environment

PROBLEM_TABLES = {
    'oj_problem', 'oj_knowledge_tag', 'oj_problem_tag', 'oj_problem_favorite',
    'oj_problem_solution', 'oj_test_case', 'oj_problem_evaluation',
    'oj_ai_problem_generation', 'oj_ai_test_generation', 'oj_ai_test_input_candidate', 'oj_ai_generation_call',
    'oj_problem_contest_operation', 'oj_problem_contest_use',
    'oj_problem_evaluation_change', 'oj_problem_evaluation_scope', 'oj_ai_task',
}
assert PROBLEM_TABLES.issubset(TABLES) and PROBLEM_TABLES.isdisjoint(SUBMISSION_TABLES)


class ProblemDatabase(SubmissionDatabase):
    def owner_accounts(self):
        accounts = super().owner_accounts()
        username, password = required('PROBLEM_DB_USERNAME'), required('PROBLEM_DB_PASSWORD')
        if not re.fullmatch(r'codingstar_[A-Za-z0-9_]{1,22}', username) or username == self.admin or len(password) < 20:
            raise ValueError('Use a dedicated codingstar_ problem account and a password of at least 20 characters')
        accounts.append((username, password))
        if len({account[0] for account in accounts}) != 4:
            raise ValueError('All four runtime accounts must be distinct')
        return accounts

    def ownership(self, legacy=False):
        remaining = set(TABLES) - {'oj_user'} - SUBMISSION_TABLES
        return [{'oj_user'}, remaining if legacy else remaining - PROBLEM_TABLES,
                SUBMISSION_TABLES, set() if legacy else PROBLEM_TABLES]

    def require_ai_quiescent(self):
        for table, statuses in (
                ('oj_ai_test_generation', "'GENERATING','VALIDATING','EXECUTING'"),
                ('oj_ai_problem_generation', "'GENERATING','VALIDATING'")):
            exists = self.execute("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='" + self.name
                                  + "' AND table_name='" + table + "';").strip()
            if exists == b'1' and self.execute('SELECT COUNT(*) FROM ' + table + ' WHERE status IN (' + statuses + ');').strip() != b'0':
                raise RuntimeError('Finish active AI workflows before switching the problem writer; do not repeat uncertain model calls')

    def migrate(self, seed_demo=False):
        # Explicit offline recovery is necessary for old crashed workers without a call journal.
        # It never runs at application startup or during an ordinary writer-grant switch.
        if os.environ.get('AI_WORKERS_STOPPED', '').lower() != 'true':
            self.require_ai_quiescent()
        super().migrate(seed_demo)

    def provision(self, legacy=False):
        self.require_ai_quiescent()
        # The baseline core understands these same tables; no data restoration or inverse DDL.
        super().provision(legacy)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['backup', 'migrate', 'grant', 'verify', 'rollback-grants', 'verify-rollback'])
    parser.add_argument('--env-file', type=Path)
    parser.add_argument('--output', type=Path)
    parser.add_argument('--seed-demo', action='store_true', help='Only for a new isolated validation database')
    args = parser.parse_args()
    try:
        if args.env_file: load_environment(args.env_file)
        if args.seed_demo and args.action != 'migrate': raise ValueError('--seed-demo is only valid with migrate')
        database = ProblemDatabase()
        if args.action == 'backup':
            if args.output is None: raise ValueError('backup requires --output')
            database.backup(args.output)
        elif args.action == 'migrate': database.migrate(args.seed_demo)
        elif args.action == 'grant': database.provision()
        elif args.action == 'verify': database.verify()
        elif args.action == 'rollback-grants': database.provision(legacy=True)
        else: database.verify(legacy=True)
        print(json.dumps(dict(status='passed', action=args.action, problem_tables=len(PROBLEM_TABLES),
                              submission_tables=len(SUBMISSION_TABLES), schema_tables=len(TABLES))))
        return 0
    except (OSError, ValueError, RuntimeError, subprocess.TimeoutExpired) as error:
        print(json.dumps(dict(status='failed', error=str(error))))
        return 1


if __name__ == '__main__': raise SystemExit(main())
