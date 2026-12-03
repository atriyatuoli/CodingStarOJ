"""Install the additive coach schema and provision its dedicated table-scoped MySQL account."""
import argparse
import os
from pathlib import Path
import re
import subprocess

from user_service_database import BACKEND, DML, Database, identifier, literal, load_environment, required

SCHEMA = BACKEND / 'coach-service/src/main/resources/coach-schema.sql'
TABLES = set(re.findall(r'CREATE TABLE IF NOT EXISTS (oj_coach_\w+)', SCHEMA.read_text(encoding='utf-8')))


def account(database):
    name = identifier(required('COACH_DB_USERNAME'))
    password = required('COACH_DB_PASSWORD')
    others = {os.environ.get(owner + '_DB_USERNAME') for owner in ('USER', 'CORE', 'SUBMISSION', 'PROBLEM', 'CONTEST')}
    if not re.fullmatch(r'codingstar_coach(?:_[A-Za-z0-9_]{1,12})?', name) or name in others or name == database.admin:
        raise ValueError('Use a dedicated codingstar_coach account')
    if len(password) < 20:
        raise ValueError('Coach database password must contain at least 20 characters')
    host = os.environ.get('APP_DB_ACCOUNT_HOST', '%')
    if not re.fullmatch(r'[A-Za-z0-9_.:%-]{1,255}', host):
        raise ValueError('Invalid account host')
    return name, password, literal(name) + '@' + literal(host)


def grants(database, name, password):
    rows = database.execute('SHOW GRANTS;', name, password, select_database=False).decode('utf-8').splitlines()
    owned = set()
    for row in rows:
        if 'WITH GRANT OPTION' in row or ' ON ' not in row:
            raise ValueError('Unexpected inherited or delegable coach privilege')
        permissions, scope = row.removeprefix('GRANT ').split(' ON ', 1)
        if permissions == 'USAGE':
            continue
        match = re.match(r'\x60' + re.escape(database.name) + r'\x60\.\x60(oj_coach_\w+)\x60 TO ', scope)
        if not match or match[1] not in TABLES or set(permissions.split(', ')) != set(DML.split(', ')):
            raise ValueError('Unexpected privileges on coach account')
        owned.add(match[1])
    return owned


def run(database, action):
    if action == 'migrate':
        database.execute(f'CREATE DATABASE IF NOT EXISTS `{database.name}` CHARACTER SET utf8mb4;', select_database=False)
        database.execute(SCHEMA.read_text(encoding='utf-8'))
        return
    name, password, target = account(database)
    prefix = "SET SESSION sql_mode='NO_BACKSLASH_ESCAPES';\n"
    if action == 'grant':
        database.execute(prefix + 'CREATE USER IF NOT EXISTS ' + target + ' IDENTIFIED BY ' + literal(password) + ';')
    owned = grants(database, name, password)
    if action == 'grant':
        for table in sorted(TABLES - owned):
            database.execute(prefix + f'GRANT {DML} ON `{database.name}`.`{table}` TO ' + target + ';')
    if action == 'rollback-grants':
        for table in sorted(owned):
            database.execute(prefix + f'REVOKE {DML} ON `{database.name}`.`{table}` FROM ' + target + ';')
    expected = set() if action == 'rollback-grants' else TABLES
    if grants(database, name, password) != expected:
        raise RuntimeError('Coach account verification failed')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=('migrate', 'grant', 'verify', 'rollback-grants'))
    parser.add_argument('--env-file', type=Path)
    args = parser.parse_args()
    try:
        if args.env_file:
            load_environment(args.env_file)
        name = os.environ.get('COACH_DATABASE', 'codingstar_coach')
        if name == os.environ.get('MYSQL_DATABASE', 'codingstaroj'):
            raise ValueError('Coach storage must use its own database')
        run(Database(name), args.action)
        print(f'Coach {args.action} passed ({len(TABLES)} owner tables)')
        return 0
    except (OSError, ValueError, RuntimeError, subprocess.TimeoutExpired) as error:
        print(str(error))
        return 1


if __name__ == '__main__':
    raise SystemExit(main())
