"""Explicit three-owner MySQL migration, grants, verification and baseline rollback. Never prints secrets."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess

from user_service_database import Database, TABLES, DML, required, literal, load_environment

SUBMISSION_TABLES={
    'oj_submission','oj_submission_case','oj_submission_admission','oj_judge_task',
    'oj_judge_execution_audit','oj_submission_result_outbox','oj_submission_rejudge_request',
    'oj_submission_rejudge_fence',
    'oj_submission_evaluation_change','oj_submission_evaluation_member',
    'oj_leaderboard_stream','oj_leaderboard_event',
}
assert SUBMISSION_TABLES.issubset(TABLES)


class SubmissionDatabase(Database):
    def owner_accounts(self):
        existing=super().accounts()
        submission=(required('SUBMISSION_DB_USERNAME'),required('SUBMISSION_DB_PASSWORD'))
        username,password=submission
        if not re.fullmatch(r'codingstar_[A-Za-z0-9_]{1,22}',username) or username==self.admin or len(password)<20:
            raise ValueError('Use a dedicated codingstar_ submission account and a password of at least 20 characters')
        accounts=[*existing,submission]
        if len({account[0] for account in accounts})!=3: raise ValueError('All three runtime accounts must be distinct')
        return accounts

    def ownership(self,legacy=False):
        remaining=set(TABLES)-{'oj_user'}
        return [{'oj_user'},remaining if legacy else remaining-SUBMISSION_TABLES,set() if legacy else SUBMISSION_TABLES]

    def provision(self,legacy=False):
        if legacy:
            if self.execute("SELECT COUNT(*) FROM oj_problem_evaluation_change WHERE state NOT IN ('APPLIED','FAILED');").strip()!=b'0':
                raise RuntimeError('Finish evaluation changes before switching to the baseline writer')
            if self.execute("SELECT COUNT(*) FROM oj_submission_evaluation_change WHERE state IN ('PREPARING','PREPARED');").strip()!=b'0':
                raise RuntimeError('Commit prepared submission rounds before switching to the baseline writer')
            if self.execute("SELECT COUNT(*) FROM oj_submission WHERE status='WAITING_REJUDGE';").strip()!=b'0':
                raise RuntimeError('Dispatch deferred rejudge rounds before switching to the baseline writer')
            if self.execute("SELECT COUNT(*) FROM oj_contest_operation WHERE state NOT IN ('APPLIED','FAILED');").strip()!=b'0':
                raise RuntimeError('Finish or compensate contest operations before switching to the baseline writer')
            if self.execute("SELECT COUNT(*) FROM oj_problem_contest_operation WHERE state IN ('NEW','PREPARED');").strip()!=b'0':
                raise RuntimeError('Finish or compensate problem-use reservations before switching to the baseline writer')
            for table in ('oj_contest_rejudge_outbox','oj_submission_rejudge_request'):
                if self.execute('SELECT COUNT(*) FROM `'+table+'` WHERE completed_at IS NULL;').strip()!=b'0':
                    raise RuntimeError('Finish durable rejudge handoffs before switching to the baseline writer')
        host=os.environ.get('APP_DB_ACCOUNT_HOST','%')
        if not re.fullmatch(r'[A-Za-z0-9_.:%-]{1,255}',host): raise ValueError('Invalid runtime account host')
        commands=["SET SESSION sql_mode='NO_BACKSLASH_ESCAPES';"]
        for (username,password),tables in zip(self.owner_accounts(),self.ownership(legacy)):
            account=literal(username)+'@'+literal(host)
            commands.extend(['CREATE USER IF NOT EXISTS '+account+' IDENTIFIED BY '+literal(password)+';',
                             'REVOKE ALL PRIVILEGES, GRANT OPTION FROM '+account+';'])
            commands.extend('GRANT '+DML+' ON `'+self.name+'`.`'+table+'` TO '+account+';' for table in sorted(tables))
        self.execute('\n'.join(commands))
        self.verify(legacy)

    def verify(self,legacy=False):
        for (username,password),owned in zip(self.owner_accounts(),self.ownership(legacy)):
            for table in TABLES:
                for query in ('SELECT 1 FROM `'+self.name+'`.`'+table+'` LIMIT 0;','DELETE FROM `'+self.name+'`.`'+table+'` WHERE FALSE;'):
                    self.execute(query,username,password,expect_denied=table not in owned,select_database=bool(owned))
            grants=self.execute('SHOW GRANTS;',username,password,select_database=bool(owned)).decode('utf-8')
            actual=set()
            for grant in grants.splitlines():
                if ' ON ' not in grant or 'WITH GRANT OPTION' in grant:
                    raise RuntimeError('Runtime accounts must not inherit roles or grant privileges')
                permissions=grant.split(' ON ',1)[0].removeprefix('GRANT ')
                if permissions=='USAGE': continue
                table=re.search(r' ON `'+re.escape(self.name)+r'`\.`(oj_\w+)` TO ',grant)
                if not table or set(permissions.split(', '))!={'SELECT','INSERT','UPDATE','DELETE'}:
                    raise RuntimeError('Runtime privileges must be table-scoped DML only')
                actual.add(table[1])
            if actual!=owned: raise RuntimeError('Runtime table grants do not match the selected service ownership')

    def backup(self,path):
        executable=shutil.which('mysqldump')
        if executable is None: raise ValueError('mysqldump is required for a consistent private backup')
        path=path.resolve()
        path.parent.mkdir(parents=True,exist_ok=True)
        if path.exists(): raise ValueError('Backup output already exists; choose a new private path')
        command=[executable,'--protocol=TCP','--host='+required('MYSQL_HOST'),
                 '--port='+str(int(os.environ.get('MYSQL_PORT','3307'))),'--user='+self.admin,
                 '--single-transaction','--no-tablespaces','--set-gtid-purged=OFF','--hex-blob','--databases',self.name]
        with path.open('wb') as output:
            result=subprocess.run(command,stdout=output,stderr=subprocess.PIPE,
                                  env=dict(os.environ,MYSQL_PWD=self.admin_password),timeout=180)
        if result.returncode: raise RuntimeError('Database backup failed; do not migrate until a backup succeeds')


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action',choices=['backup','migrate','grant','verify','rollback-grants','verify-rollback'])
    parser.add_argument('--env-file',type=Path)
    parser.add_argument('--output',type=Path,help='New private backup path, normally under the ignored .runtime directory')
    parser.add_argument('--seed-demo',action='store_true',help='Only for a new isolated validation database')
    args=parser.parse_args()
    try:
        if args.env_file: load_environment(args.env_file)
        if args.seed_demo and args.action!='migrate': raise ValueError('--seed-demo is only valid with migrate')
        database=SubmissionDatabase()
        if args.action=='backup':
            if args.output is None: raise ValueError('backup requires --output')
            database.backup(args.output)
        elif args.action=='migrate': database.migrate(args.seed_demo)
        elif args.action=='grant': database.provision()
        elif args.action=='verify': database.verify()
        elif args.action=='rollback-grants': database.provision(legacy=True)
        else: database.verify(legacy=True)
        print(json.dumps(dict(status='passed',action=args.action,submission_tables=len(SUBMISSION_TABLES),schema_tables=len(TABLES))))
        return 0
    except (OSError,ValueError,RuntimeError,subprocess.TimeoutExpired) as error:
        print(json.dumps(dict(status='failed',error=str(error))))
        return 1


if __name__=='__main__': raise SystemExit(main())
