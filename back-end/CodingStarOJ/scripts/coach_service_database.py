"""Install coach and assignment tables and verify disjoint MySQL owners."""
import argparse
import os
from pathlib import Path
import re
import subprocess

from user_service_database import BACKEND, DML, Database, identifier, literal, load_environment, required

SCHEMA = BACKEND / 'coach-service/src/main/resources/coach-schema.sql'
TABLES = set(re.findall(r'CREATE TABLE IF NOT EXISTS (oj_coach_\w+)', SCHEMA.read_text(encoding='utf-8')))


ASSIGNMENT_SCHEMA = BACKEND / 'assignment-service/src/main/resources/assignment-schema.sql'
ASSIGNMENT_TABLES = set(re.findall(r'CREATE TABLE IF NOT EXISTS (oj_coach_assignment\w*)', ASSIGNMENT_SCHEMA.read_text(encoding='utf-8')))
if not TABLES or len(ASSIGNMENT_TABLES) != 4 or TABLES & ASSIGNMENT_TABLES:
    raise ValueError('Invalid coach or assignment table ownership')


def account(database, owner):
    name = identifier(required(owner + '_DB_USERNAME'))
    password = required(owner + '_DB_PASSWORD')
    prefix = 'codingstar_' + owner.lower()
    others = {os.environ.get(owner + '_DB_USERNAME') for owner in ('USER', 'CORE', 'SUBMISSION', 'PROBLEM', 'CONTEST')}
    if len(name) > 32 or not re.fullmatch(prefix + r'(?:_[A-Za-z0-9_]{1,12})?', name) or name in others or name == database.admin:
        raise ValueError(f'Use a dedicated {prefix} account')
    if len(password) < 20:
        raise ValueError('Runtime database password must contain at least 20 characters')
    host = os.environ.get('APP_DB_ACCOUNT_HOST', '%')
    if not re.fullmatch(r'[A-Za-z0-9_.:%-]{1,255}', host):
        raise ValueError('Invalid account host')
    return name, password, literal(name) + '@' + literal(host)


def grants(database, name, password, allowed):
    rows = database.execute('SHOW GRANTS;', name, password, select_database=False).decode('utf-8').splitlines()
    owned = set()
    for row in rows:
        if 'WITH GRANT OPTION' in row or ' ON ' not in row:
            raise ValueError('Unexpected inherited or delegable coach privilege')
        permissions, scope = row.removeprefix('GRANT ').split(' ON ', 1)
        if permissions == 'USAGE':
            continue
        match = re.match(r'\x60' + re.escape(database.name) + r'\x60\.\x60(oj_coach_\w+)\x60 TO ', scope)
        if not match or match[1] not in allowed or set(permissions.split(', ')) != set(DML.split(', ')):
            raise ValueError('Unexpected privileges on coach account')
        owned.add(match[1])
    return owned


def reconcile(database, identity, expected, allowed, action):
    name, password, target = identity
    prefix = "SET SESSION sql_mode='NO_BACKSLASH_ESCAPES';\n"
    if action == 'grant':
        database.execute(prefix + 'CREATE USER IF NOT EXISTS ' + target + ' IDENTIFIED BY ' + literal(password) + ';')
    owned = grants(database, name, password, allowed)
    if action == 'rollback-grants':
        expected = set()
    if action != 'verify':
        for table in sorted(expected - owned):
            database.execute(prefix + f'GRANT {DML} ON `{database.name}`.`{table}` TO {target};')
        for table in sorted(owned - expected):
            database.execute(prefix + f'REVOKE {DML} ON `{database.name}`.`{table}` FROM {target};')
    if grants(database, name, password, allowed) != expected:
        raise RuntimeError('Table grant verification failed for ' + name)


def run(database, action):
    if action == 'migrate':
        database.execute(f'CREATE DATABASE IF NOT EXISTS `{database.name}` CHARACTER SET utf8mb4;', select_database=False)
        for schema in (SCHEMA, ASSIGNMENT_SCHEMA):
            database.execute(schema.read_text(encoding='utf-8'))
        return
    coach = account(database, 'COACH')
    assignment = account(database, 'ASSIGNMENT')
    # Transfer the existing four tables in place. Establish the new owner before
    # dropping the previous owner's table grants; no rows or users are removed.
    combined = TABLES | ASSIGNMENT_TABLES
    if action == 'restore-combined':
        reconcile(database, coach, combined, combined, action)
        reconcile(database, assignment, set(), ASSIGNMENT_TABLES, action)
    else:
        reconcile(database, assignment, ASSIGNMENT_TABLES, ASSIGNMENT_TABLES, action)
        reconcile(database, coach, TABLES, combined, action)
        if action in ('grant', 'verify'):
            for owner, own, other in ((coach, TABLES, ASSIGNMENT_TABLES), (assignment, ASSIGNMENT_TABLES, TABLES)):
                database.execute(f'SELECT 1 FROM `{min(own)}` LIMIT 0;', *owner[:2])
                database.execute(f'SELECT 1 FROM `{min(other)}` LIMIT 0;', *owner[:2], expect_denied=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=('migrate', 'grant', 'verify', 'rollback-grants', 'restore-combined'))
    parser.add_argument('--env-file', type=Path)
    args = parser.parse_args()
    try:
        if args.env_file:
            load_environment(args.env_file)
        name = os.environ.get('COACH_DATABASE', 'codingstar_coach')
        if name == os.environ.get('MYSQL_DATABASE', 'codingstaroj'):
            raise ValueError('Coach storage must use its own database')
        run(Database(name), args.action)
        print(f'Coach {args.action} passed ({len(TABLES)} coach, {len(ASSIGNMENT_TABLES)} assignment tables)')
        return 0
    except (OSError, ValueError, RuntimeError, subprocess.TimeoutExpired) as error:
        print(str(error))
        return 1


if __name__ == '__main__':
    raise SystemExit(main())
