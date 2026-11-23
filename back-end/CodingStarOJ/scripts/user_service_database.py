"""Offline schema migration and table-scoped MySQL accounts. Requires the existing mysql CLI."""
import argparse
import json
import os
import re
import shutil
import subprocess
from pathlib import Path

BACKEND = Path(__file__).resolve().parents[1]
SCHEMA = BACKEND / 'database/schema.sql'
USE_SCHEMA = BACKEND / 'problem-service/src/main/resources/problem-use-schema.sql'
OPERATION_SCHEMA = BACKEND / 'contest-service/src/main/resources/contest-operation-schema.sql'
PROBLEM_CHANGE_SCHEMA = BACKEND / 'problem-service/src/main/resources/problem-evaluation-change-schema.sql'
SUBMISSION_CHANGE_SCHEMA = BACKEND / 'submission-service/src/main/resources/evaluation-change-schema.sql'
LEADERBOARD_EVENTS_SCHEMA = BACKEND / 'submission-service/src/main/resources/leaderboard-events-schema.sql'
LEADERBOARD_PROJECTION_SCHEMA = BACKEND / 'contest-service/src/main/resources/leaderboard-projection-schema.sql'
AI_TASK_SCHEMA = BACKEND / 'problem-service/src/main/resources/ai-task-schema.sql'
TABLES = re.findall(r'CREATE TABLE IF NOT EXISTS (oj_\w+)', '\n'.join(
    path.read_text(encoding='utf-8-sig') for path in (SCHEMA, USE_SCHEMA, OPERATION_SCHEMA, PROBLEM_CHANGE_SCHEMA, SUBMISSION_CHANGE_SCHEMA,
                                                    LEADERBOARD_EVENTS_SCHEMA, LEADERBOARD_PROJECTION_SCHEMA, AI_TASK_SCHEMA)))
DML = 'SELECT, INSERT, UPDATE, DELETE'


def load_environment(path):
    """Literal KEY=VALUE only: never evaluate shell expressions from a private environment file."""
    for line in path.read_text(encoding='utf-8-sig').splitlines():
        if not line.strip() or line.lstrip().startswith('#'):
            continue
        key, separator, value = line.partition('=')
        if not separator or not re.fullmatch(r'[A-Za-z_][A-Za-z0-9_]*', key.strip()):
            raise ValueError('Environment file must contain literal KEY=VALUE lines')
        value = value.strip()
        if len(value) >= 2 and value[0] == value[-1] and value[0] in '\"\'':
            value = value[1:-1]
        os.environ.setdefault(key.strip(), value)


def required(name):
    value = os.environ.get(name, '')
    if not value:
        raise ValueError('Missing environment variable: ' + name)
    return value


def identifier(value):
    if not re.fullmatch(r'[A-Za-z0-9_]{1,64}', value):
        raise ValueError('Database/account identifiers must contain only letters, digits and underscores')
    return value


def literal(value):
    # Every administration command sets NO_BACKSLASH_ESCAPES before using literals.
    return "'" + value.replace("'", "''") + "'"


class Database:
    def __init__(self, database_name=None):
        self.executable = shutil.which('mysql')
        if not self.executable:
            raise ValueError('mysql CLI is required')
        self.name = identifier(database_name or required('MYSQL_DATABASE'))
        self.admin = required('MIGRATION_DB_USERNAME')
        self.admin_password = required('MIGRATION_DB_PASSWORD')
        self.arguments = [self.executable, '--protocol=TCP', '--host=' + required('MYSQL_HOST'),
                          '--port=' + str(int(os.environ.get('MYSQL_PORT', '3307'))),
                          '--connect-timeout=5', '--default-character-set=utf8mb4',
                          '--batch', '--skip-column-names', '--database=' + self.name]

    def execute(self, query, username=None, password=None, expect_denied=False, select_database=True):
        arguments=self.arguments if select_database else [arg for arg in self.arguments if not arg.startswith('--database=')]
        result = subprocess.run([*arguments, '--user=' + (username or self.admin)],
                                input=query.encode('utf-8'), capture_output=True, timeout=90,
                                env=dict(os.environ, MYSQL_PWD=password if password is not None else self.admin_password))
        code = re.search(rb'ERROR (\d+)\b', result.stderr)
        if expect_denied:
            # Authentication/network errors do not prove table isolation. DML is intentionally zero-row.
            if result.returncode and code and code[1] in (b'1142', b'1143'):
                return b''
            observed = 'command succeeded' if not result.returncode else 'MySQL error ' + (code[1].decode() if code else 'unavailable')
            raise RuntimeError('Expected cross-domain table access to be denied; observed ' + observed)
        if result.returncode:
            raise RuntimeError('Database command failed; error code ' + (code[1].decode() if code else 'unavailable'))
        return result.stdout

    def migrate(self, seed_demo=False):
        self.execute(SCHEMA.read_text(encoding='utf-8-sig'))
        self.execute(USE_SCHEMA.read_text(encoding='utf-8-sig'))
        self.execute(OPERATION_SCHEMA.read_text(encoding='utf-8-sig'))
        self.execute(PROBLEM_CHANGE_SCHEMA.read_text(encoding='utf-8-sig'))
        self.execute(SUBMISSION_CHANGE_SCHEMA.read_text(encoding='utf-8-sig'))
        if self.execute("SELECT COUNT(*) FROM oj_problem_evaluation_change WHERE state NOT IN ('APPLIED','FAILED');").strip()!=b'0':
            raise RuntimeError('Resolve pending evaluation changes before offline migration')
        if self.execute("SELECT COUNT(*) FROM oj_submission_evaluation_change WHERE state IN ('PREPARING','PREPARED');").strip()!=b'0':
            raise RuntimeError('Resolve prepared submission rounds before offline migration')
        if self.execute("SELECT COUNT(*) FROM oj_contest_rejudge_outbox WHERE completed_at IS NULL;").strip()!=b'0':
            raise RuntimeError('Drain baseline rejudge handoffs before offline migration')
        # Offline ownership migration only. Finish every pending decision before reconciling
        # legacy facts, including when returning from a baseline writer after rollback.
        if self.execute("SELECT COUNT(*) FROM oj_contest_operation WHERE state NOT IN ('APPLIED','FAILED');").strip()!=b'0':
            raise RuntimeError('Resolve pending contest operations before offline migration')
        if self.execute("SELECT COUNT(*) FROM oj_problem_contest_operation WHERE state IN ('NEW','PREPARED');").strip()!=b'0':
            raise RuntimeError('Resolve pending problem-use reservations before offline migration')
        self.execute('''START TRANSACTION;
            DELETE FROM oj_problem_contest_use WHERE state='ACTIVE';
            INSERT INTO oj_problem_contest_use
            (contest_id,problem_id,operation_id,state,contest_status,end_at,problems_public)
            SELECT c.id,cp.problem_id,CONCAT('legacy-',c.id),'ACTIVE',c.status,c.end_at,c.problems_public
            FROM oj_contest c JOIN oj_contest_problem cp ON cp.contest_id=c.id;
            COMMIT;''')
        if seed_demo:
            self.execute((BACKEND / 'database/data.sql').read_text(encoding='utf-8-sig'))
        self.execute(LEADERBOARD_EVENTS_SCHEMA.read_text(encoding='utf-8-sig'))
        self.execute(LEADERBOARD_PROJECTION_SCHEMA.read_text(encoding='utf-8-sig'))
        self.execute((BACKEND / 'submission-service/src/main/resources/leaderboard-events-backfill.sql').read_text(encoding='utf-8-sig'))
        self.migrate_ai_tasks()

    def migrate_ai_tasks(self):
        """Offline, repeatable AI-only upgrade; never reset an existing task deadline or retry chain."""
        schema = AI_TASK_SCHEMA.read_text(encoding='utf-8-sig')
        self.execute(schema)
        existing = set(self.execute("SELECT column_name FROM information_schema.columns WHERE table_schema="
            + literal(self.name) + " AND table_name='oj_ai_task';").decode().splitlines())
        for name, definition in re.findall(r'^    ([a-z][a-z0-9_]*) (.+)$', schema, re.MULTILINE):
            if name not in existing:
                self.execute('ALTER TABLE oj_ai_task ADD COLUMN `' + name + '` ' + definition.rstrip(','))
        for name in ('ai-task-backfill.sql', 'ai-task-budget-backfill.sql'):
            self.execute((BACKEND / 'problem-service/src/main/resources' / name).read_text(encoding='utf-8-sig'))

    def accounts(self):
        accounts = [(required(prefix + '_DB_USERNAME'), required(prefix + '_DB_PASSWORD'))
                    for prefix in ('USER', 'CORE')]
        for username, password in accounts:
            if not re.fullmatch(r'codingstar_[A-Za-z0-9_]{1,22}', username) or username == self.admin:
                raise ValueError('Use dedicated codingstar_ runtime accounts, distinct from the administrator')
            if len(password) < 20:
                raise ValueError('Runtime account passwords must contain at least 20 characters')
        if accounts[0][0] == accounts[1][0]:
            raise ValueError('User and core runtime accounts must be different')
        return accounts

    def provision(self):
        account_host = os.environ.get('APP_DB_ACCOUNT_HOST', '%')
        if not re.fullmatch(r'[A-Za-z0-9_.:%-]{1,255}', account_host):
            raise ValueError('Invalid runtime account host')
        commands = ["SET SESSION sql_mode = 'NO_BACKSLASH_ESCAPES';"]
        for (username, password), tables in zip(self.accounts(), [['oj_user'], [table for table in TABLES if table != 'oj_user']]):
            account = literal(username) + '@' + literal(account_host)
            # The named accounts are dedicated to this application. Do not use administrator accounts here.
            # IF NOT EXISTS preserves existing passwords; verify rejects a mismatched supplied password.
            commands.append('CREATE USER IF NOT EXISTS ' + account + ' IDENTIFIED BY ' + literal(password) + ';')
            commands.append('REVOKE ALL PRIVILEGES, GRANT OPTION FROM ' + account + ';')
            commands.extend('GRANT ' + DML + ' ON `' + self.name + '`.`' + table + '` TO ' + account + ';' for table in tables)
        self.execute('\n'.join(commands))
        self.verify()

    def verify(self):
        for (username, password), owned, forbidden in zip(self.accounts(), ['oj_user', 'oj_problem'], ['oj_problem', 'oj_user']):
            self.execute('SELECT 1 FROM `' + owned + '` LIMIT 0;', username, password)
            self.execute('UPDATE `' + owned + '` SET id=id WHERE FALSE;', username, password)
            for query in ['SELECT 1 FROM `' + forbidden + '` LIMIT 0;',
                          'INSERT INTO `' + forbidden + '` (id) SELECT -1 WHERE FALSE;',
                          'UPDATE `' + forbidden + '` SET id=id WHERE FALSE;',
                          'DELETE FROM `' + forbidden + '` WHERE FALSE;']:
                self.execute(query, username, password, expect_denied=True)
            grants = self.execute('SHOW GRANTS;', username, password).decode('utf-8')
            expected = {'oj_user'} if owned == 'oj_user' else set(TABLES) - {'oj_user'}
            actual = set()
            for grant in grants.splitlines():
                if ' ON ' not in grant or 'WITH GRANT OPTION' in grant:
                    raise RuntimeError('Runtime accounts must not inherit roles or grant privileges')
                permissions = grant.split(' ON ', 1)[0].removeprefix('GRANT ')
                if not set(permissions.split(', ')).issubset({'USAGE', 'SELECT', 'INSERT', 'UPDATE', 'DELETE'}):
                    raise RuntimeError('Runtime accounts must not have schema administration privileges')
                if permissions != 'USAGE':
                    table = re.search(r' ON `' + re.escape(self.name) + r'`\.`(oj_\w+)` TO ', grant)
                    if not table or set(permissions.split(', ')) != {'SELECT', 'INSERT', 'UPDATE', 'DELETE'}:
                        raise RuntimeError('Runtime grants must be scoped to individual owned tables with DML only')
                    actual.add(table[1])
            if actual != expected:
                raise RuntimeError('Runtime table grants do not match the service ownership')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['migrate', 'grant', 'verify'])
    parser.add_argument('--env-file', type=Path, help='Private literal KEY=VALUE configuration; never commit it')
    parser.add_argument('--seed-demo', action='store_true', help='Only for a fresh isolated demo database')
    args = parser.parse_args()
    try:
        if args.seed_demo and args.action != 'migrate':
            raise ValueError('--seed-demo is only valid with migrate')
        if args.env_file:
            load_environment(args.env_file)
        database = Database()
        if args.action == 'migrate':
            database.migrate(args.seed_demo)
        elif args.action == 'grant':
            database.provision()
        else:
            database.verify()
        print(json.dumps(dict(action=args.action, status='passed', schema_tables=len(TABLES))))
        return 0
    except (OSError, ValueError, RuntimeError, subprocess.TimeoutExpired) as error:
        print(json.dumps(dict(status='failed', error=str(error))))
        return 1


if __name__ == '__main__':
    raise SystemExit(main())
