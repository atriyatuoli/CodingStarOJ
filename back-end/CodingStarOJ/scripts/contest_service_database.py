"""Offline contest-owner switch; four active owners and a retired core with no table grants."""
import argparse
import json
from pathlib import Path
import re
import subprocess

from problem_service_database import ProblemDatabase, PROBLEM_TABLES
from submission_service_database import SUBMISSION_TABLES
from user_service_database import TABLES, required, load_environment

CONTEST_TABLES = {
    'oj_contest', 'oj_contest_problem', 'oj_contest_registration', 'oj_contest_rejudge_outbox',
    'oj_contest_operation', 'oj_contest_operation_problem', 'oj_leaderboard_checkpoint',
    'oj_leaderboard_rebuild', 'oj_leaderboard_inbox', 'oj_leaderboard_projection',
}
assert CONTEST_TABLES.isdisjoint(PROBLEM_TABLES | SUBMISSION_TABLES | {'oj_user'})
assert CONTEST_TABLES | PROBLEM_TABLES | SUBMISSION_TABLES | {'oj_user'} == set(TABLES)


class ContestDatabase(ProblemDatabase):
    def owner_accounts(self):
        # Keep the retired account explicit, so verification proves it has lost table access.
        accounts = super().owner_accounts()
        username, password = required('CONTEST_DB_USERNAME'), required('CONTEST_DB_PASSWORD')
        if not re.fullmatch(r'codingstar_[A-Za-z0-9_]{1,22}', username) or username == self.admin or len(password) < 20:
            raise ValueError('Use a dedicated codingstar_ contest account and a password of at least 20 characters')
        accounts.append((username, password))
        if len({account[0] for account in accounts}) != 5:
            raise ValueError('The four active runtime accounts and retired core must be distinct')
        return accounts

    def ownership(self, legacy=False):
        # Rollback changes only the contest owner, never the user/problem/submission boundaries.
        return [{'oj_user'}, CONTEST_TABLES if legacy else set(), SUBMISSION_TABLES,
                PROBLEM_TABLES, set() if legacy else CONTEST_TABLES]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['backup', 'migrate', 'grant', 'verify', 'rollback-grants', 'verify-rollback'])
    parser.add_argument('--env-file', type=Path)
    parser.add_argument('--output', type=Path)
    parser.add_argument('--seed-demo', action='store_true', help='Only for a new isolated validation database')
    args = parser.parse_args()
    try:
        if args.env_file:
            load_environment(args.env_file)
        if args.seed_demo and args.action != 'migrate':
            raise ValueError('--seed-demo is only valid with migrate')
        database = ContestDatabase()
        if args.action == 'backup':
            if args.output is None:
                raise ValueError('backup requires --output')
            database.backup(args.output)
        elif args.action == 'migrate':
            database.migrate(args.seed_demo)
        elif args.action == 'grant':
            database.provision()
        elif args.action == 'verify':
            database.verify()
        elif args.action == 'rollback-grants':
            database.provision(legacy=True)
        else:
            database.verify(legacy=True)
        print(json.dumps(dict(status='passed', action=args.action, active_runtime_accounts=4,
                              contest_tables=len(CONTEST_TABLES), schema_tables=len(TABLES))))
        return 0
    except (OSError, ValueError, RuntimeError, subprocess.TimeoutExpired) as error:
        print(json.dumps(dict(status='failed', error=str(error))))
        return 1


if __name__ == '__main__':
    raise SystemExit(main())
