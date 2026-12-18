"""Migration operator seam: compare private checkpoints without discarding accepted increments."""
import json
from contextlib import contextmanager
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import threading
import unittest

SCRIPT = Path(__file__).resolve().parents[1] / 'migration_rehearsal.py'
sys.path.insert(0, str(SCRIPT.parent))
from migration_rehearsal import supports_limit_policy
from user_service_database import Database, literal, load_environment


class MigrationRehearsalTests(unittest.TestCase):
    def test_pending_binding_recognizes_historical_and_current_limit_policies(self):
        legacy = dict(schemaVersion=1)
        self.assertTrue(supports_limit_policy(legacy))
        self.assertFalse(supports_limit_policy(dict(legacy, languageLimits={})))
        budgets = {language: dict(timeLimitMs=time, memoryLimitMb=memory) for language, time, memory in
                   [('PYTHON3', 2000, 512), ('CPP17', 1000, 256), ('C17', 1000, 256)]}
        current = dict(schemaVersion=2, problem=dict(supportedLanguages=['PYTHON3']),
                       referenceSolutions=[dict(language='C17')], languageLimits=budgets)
        self.assertTrue(supports_limit_policy(current))
        self.assertFalse(supports_limit_policy(dict(current, schemaVersion=3)))
        for language in budgets:
            with self.subTest(language=language):
                missing = dict(budgets)
                del missing[language]
                self.assertFalse(supports_limit_policy(dict(current, languageLimits=missing)))
        self.assertFalse(supports_limit_policy(dict(current, languageLimits=dict(budgets, PYTHON3={}))))

    def test_pending_binding_rejects_credential_urls_before_opening_the_database(self):
        result = subprocess.run([sys.executable, str(SCRIPT), 'bind-pending', '--offline',
            '--env-file', 'not-a-real-private-file.env', '--migration-id', '11111111-2222-4333-8444-555555555555',
            '--problem-url', 'http://operator:private-fixture-secret@127.0.0.1:8085'],
            capture_output=True, text=True, timeout=10)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(json.loads(result.stdout)['error'], 'PROBLEM_URL_MUST_BE_LOOPBACK_HTTP')
        self.assertNotIn('private-fixture-secret', result.stdout + result.stderr)

    def test_verification_keeps_new_rows_and_rejects_a_missing_accepted_row(self):
        before = dict(format='codingstar-checkpoint-v1', database='codingstar_rehearsal', scope='all',
                      tables={'oj_submission': dict(columns=['id', 'status'], primaryKey=['id'],
                                                    rows={'[71]': 'a' * 64})})
        with tempfile.TemporaryDirectory() as temporary:
            first, second = [Path(temporary) / name for name in ('before.json', 'after.json')]
            first.write_text(json.dumps(before), encoding='utf-8')
            after = json.loads(json.dumps(before))
            after['tables']['oj_submission']['rows']['[72]'] = 'b' * 64
            second.write_text(json.dumps(after), encoding='utf-8')
            args = [sys.executable, str(SCRIPT), 'verify', '--before', str(first), '--after', str(second), '--allow-new']
            result = subprocess.run(args, capture_output=True, text=True, timeout=10)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(json.loads(result.stdout)['additionalRows'], 1)

            del after['tables']['oj_submission']['rows']['[71]']
            second.write_text(json.dumps(after), encoding='utf-8')
            result = subprocess.run(args, capture_output=True, text=True, timeout=10)
            self.assertNotEqual(result.returncode, 0)
            self.assertEqual(json.loads(result.stdout)['error'], 'CHECKPOINT_ROWS_CHANGED')


@unittest.skipUnless(os.getenv('CODINGSTAR_MIGRATION_TEST_ENV_FILE'), 'Explicit isolated MySQL migration fixture required')
class MySqlMigrationRehearsalTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.environment = Path(os.environ['CODINGSTAR_MIGRATION_TEST_ENV_FILE'])
        load_environment(cls.environment)
        import re
        if not re.fullmatch('codingstar_t26cli_[a-f0-9]{12}', os.environ['MYSQL_DATABASE']):
            raise ValueError('Only an explicitly named isolated CLI fixture is permitted')
        cls.database = Database()
        cls.database.arguments.append('--raw')

    def run_cli(self, *arguments, expected=0):
        result = subprocess.run([sys.executable, str(SCRIPT), *map(str, arguments)],
                                capture_output=True, text=True, encoding='utf-8', timeout=90)
        self.assertEqual(result.returncode, expected, result.stdout + result.stderr)
        return json.loads(result.stdout)

    @contextmanager
    def snapshots(self):
        data = dict(schemaVersion=1, problem=dict(problemId=1, problemKey='P00001', archived=False,
            publicationStatus='PUBLISHED', supportedLanguages=['CPP17'], referenceReady=True), timeLimitMs=1000,
            memoryLimitMb=256, comparisonPolicy='lines-trailing-whitespace-v1',
            referenceSolutions=[dict(solutionId=2, language='CPP17', version=1)],
            cases=[dict(caseIndex=1, inputData='1 2\n', expectedOutput='3\n', sample=True),
                   dict(caseIndex=2, inputData='2 3\n', expectedOutput='5\n', sample=False)])
        snapshots = {}
        for limit in (1000, 700):
            data = dict(data, timeLimitMs=limit)
            payload = json.dumps(data, separators=(',', ':'), ensure_ascii=False)
            version = hashlib.sha256(payload.encode()).hexdigest()
            self.database.execute("SET SESSION sql_mode='NO_BACKSLASH_ESCAPES'; INSERT IGNORE INTO oj_problem_evaluation"
                "(evaluation_version,problem_id,data_json,created_at) VALUES(" + literal(version) + ',1,'
                + literal(payload) + ',CURRENT_TIMESTAMP);')
            snapshots[version] = dict(evaluationVersion=version, createdAt='2026-10-30T10:00:00', data=data, changeSequence=0)
        current, retained = snapshots.keys()

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args): pass
            def do_POST(self):
                self.send_snapshot(current)
            def do_GET(self):
                self.send_snapshot(self.path.rsplit('/', 1)[-1])
            def send_snapshot(self, version):
                if self.headers.get('X-Internal-Token') != os.environ['INTERNAL_SUBMISSION_TOKEN'] or version not in snapshots:
                    self.send_error(403)
                    return
                body = json.dumps(dict(code=200, data=snapshots[version])).encode()
                self.send_response(200)
                self.send_header('Content-Type', 'application/json')
                self.send_header('Content-Length', str(len(body)))
                self.end_headers()
                self.wfile.write(body)
        server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            yield 'http://127.0.0.1:' + str(server.server_port), current, retained
        finally:
            server.shutdown()
            server.server_close()

    def clear_submissions(self):
        self.database.execute('''DELETE a FROM oj_judge_execution_audit a JOIN oj_judge_task t ON t.id=a.task_id
              WHERE t.submission_id BETWEEN 99101 AND 99104;
            DELETE FROM oj_judge_task WHERE submission_id BETWEEN 99101 AND 99104;
            DELETE FROM oj_submission_case WHERE submission_id BETWEEN 99101 AND 99104;
            DELETE FROM oj_submission WHERE id BETWEEN 99101 AND 99104;
            DELETE FROM oj_contest_problem WHERE contest_id=9981; DELETE FROM oj_contest WHERE id=9981;''')

    def test_pending_recovery_records_new_basis_retains_fixed_basis_and_leaves_completed_results_unchanged(self):
        self.clear_submissions()
        self.addCleanup(self.clear_submissions)
        with self.snapshots() as (endpoint, current, retained), tempfile.TemporaryDirectory() as temporary:
            self.database.execute('''INSERT INTO oj_contest(id,title,description,scoring_mode,status,start_at,end_at,
                registration_start_at,registration_end_at,created_by,created_at,updated_at)
                VALUES(9981,'Synthetic','Synthetic','IOI','PUBLISHED',NOW()-INTERVAL 1 HOUR,NOW()+INTERVAL 1 HOUR,
                  NOW()-INTERVAL 2 HOUR,NOW()+INTERVAL 1 HOUR,2,NOW(),NOW());
                INSERT INTO oj_contest_problem(contest_id,problem_id,order_index,score,created_at,updated_at)
                  VALUES(9981,1,1,120,NOW(),NOW());
                INSERT INTO oj_submission(id,user_id,problem_id,problem_key,language,source_code,status,verdict,
                    created_at,contest_id,evaluation_version,evaluation_scoring_policy)
                VALUES(99101,1,1,'P00001','CPP17','synthetic-source','FINISHED','ACCEPTED',NOW(),NULL,NULL,NULL),
                    (99102,1,1,'P00001','CPP17','synthetic-source','QUEUED','PENDING',NOW(),NULL,NULL,NULL),
                    (99103,1,1,'P00001','CPP17','synthetic-source','RUNNING','PENDING',NOW(),9981,NULL,NULL),
                    (99104,1,1,'P00001','CPP17','synthetic-source','RUNNING','PENDING',NOW(),NULL,'''
                    + literal(retained) + ",'LIBRARY_FAIL_FAST_V1');" + '''
                INSERT INTO oj_submission_case(submission_id,case_index,status,time_ms,memory_kb,created_at)
                  VALUES(99101,1,'ACCEPTED',1,512,NOW()),(99103,1,'ACCEPTED',1,512,NOW());''')
            before, after = [Path(temporary)/name for name in ('before.json', 'after.json')]
            capture = ['checkpoint', '--env-file', self.environment, '--offline', '--scope', 'history']
            self.run_cli(*capture, '--output', before)
            binding = ['bind-pending', '--env-file', self.environment, '--offline', '--problem-url', endpoint,
                       '--migration-id', '11111111-2222-4333-8444-555555555555']
            self.assertEqual(self.run_cli(*binding)['bound'], 3)
            self.assertEqual(self.run_cli(*binding)['bound'], 0)
            self.run_cli(*capture, '--reference', before, '--output', after)
            self.run_cli('verify', '--before', before, '--after', after)
            rows = self.database.execute('''SELECT id,evaluation_version,evaluation_scoring_policy,evaluation_problem_score
                FROM oj_submission WHERE id BETWEEN 99102 AND 99104 ORDER BY id;''').decode().splitlines()
            self.assertEqual(rows, [f'99102\t{current}\tLIBRARY_FAIL_FAST_V1\tNULL',
                f'99103\t{current}\tCONTEST_IOI_HIDDEN_V1\t120', f'99104\t{retained}\tLIBRARY_FAIL_FAST_V1\tNULL'])
            self.assertEqual(self.database.execute("SELECT COUNT(*) FROM oj_judge_execution_audit WHERE event_type='MIGRATION_BOUND';").strip(), b'3')
            self.assertEqual(self.database.execute('SELECT COUNT(*) FROM oj_submission_case WHERE submission_id=99103;').strip(), b'0')

    def test_corrupt_stored_snapshot_rolls_back_all_pending_binding_writes(self):
        self.clear_submissions()
        self.addCleanup(self.clear_submissions)
        with self.snapshots() as (endpoint, current, retained), tempfile.TemporaryDirectory() as temporary:
            self.database.execute('''INSERT INTO oj_submission(id,user_id,problem_id,problem_key,language,source_code,status,verdict,created_at)
                VALUES(99102,1,1,'P00001','CPP17','synthetic-source','QUEUED','PENDING',NOW());
                UPDATE oj_problem_evaluation SET data_json=CONCAT(data_json,' ') WHERE evaluation_version=''' + literal(current) + ';')
            try:
                before, after = [Path(temporary)/name for name in ('before.json', 'after.json')]
                capture = ['checkpoint', '--env-file', self.environment, '--offline']
                self.run_cli(*capture, '--output', before)
                result = self.run_cli('bind-pending', '--env-file', self.environment, '--offline', '--problem-url', endpoint,
                    '--migration-id', '11111111-2222-4333-8444-555555555555', expected=1)
                self.assertEqual(result['error'], 'PENDING_BINDING_CONFLICT')
                self.run_cli(*capture, '--reference', before, '--output', after)
                self.run_cli('verify', '--before', before, '--after', after)
            finally:
                self.database.execute('UPDATE oj_problem_evaluation SET data_json=TRIM(data_json) WHERE evaluation_version=' + literal(current) + ';')

    def test_an_existing_durable_attempt_is_not_rebound_or_fenced_out_by_migration(self):
        self.clear_submissions()
        self.addCleanup(self.clear_submissions)
        self.database.execute('''INSERT INTO oj_submission(id,user_id,problem_id,problem_key,language,source_code,status,verdict,created_at)
            VALUES(99102,1,1,'P00001','CPP17','synthetic-source','RUNNING','PENDING',NOW());
            INSERT INTO oj_judge_task(id,submission_id,evaluation_round,state,next_dispatch_at,created_at,updated_at,
              lease_owner,lease_until,fencing_token)
            VALUES('22222222-3333-4444-8555-666666666666',99102,0,'RUNNING',NOW(),NOW(),NOW(),'owned-fixture',NOW()+INTERVAL 1 MINUTE,7);''')
        with tempfile.TemporaryDirectory() as temporary:
            before, after = [Path(temporary)/name for name in ('before.json', 'after.json')]
            capture = ['checkpoint', '--env-file', self.environment, '--offline']
            self.run_cli(*capture, '--output', before)
            result = self.run_cli('bind-pending', '--env-file', self.environment, '--offline', '--problem-url', 'http://127.0.0.1:1',
                '--migration-id', '11111111-2222-4333-8444-555555555555', expected=1)
            self.assertEqual(result['error'], 'PENDING_BINDING_REQUIRES_MANUAL_REVIEW')
            self.run_cli(*capture, '--reference', before, '--output', after)
            self.run_cli('verify', '--before', before, '--after', after)

    def test_private_checkpoint_projects_original_columns_and_detects_changed_business_rows(self):
        self.database.execute("DELETE FROM oj_user WHERE id=99001;")
        with tempfile.TemporaryDirectory() as temporary:
            before, after, changed = [Path(temporary) / name for name in ('before.json', 'after.json', 'changed.json')]
            args = ['checkpoint', '--env-file', self.environment, '--offline', '--scope', 'history']
            self.run_cli(*args, '--output', before)
            self.database.execute("""INSERT INTO oj_user(id,username,nickname,role,created_at,updated_at)
                VALUES(99001,'synthetic-checkpoint','Synthetic','STUDENT',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP);
                ALTER TABLE oj_user ADD COLUMN t26_checkpoint_extra VARCHAR(100);
                UPDATE oj_user SET t26_checkpoint_extra='synthetic-private-marker';""")
            try:
                self.run_cli(*args, '--reference', before, '--output', after)
                self.assertEqual(self.run_cli('verify', '--before', before, '--after', after, '--allow-new')['additionalRows'], 1)
                self.assertNotIn('synthetic-private-marker', after.read_text(encoding='utf-8'))
                self.database.execute("UPDATE oj_user SET nickname='Changed' WHERE id=99001;")
                # The increment is accepted business too: include it in the next stop-write baseline.
                baseline = Path(temporary) / 'accepted.json'
                self.run_cli(*args, '--output', baseline)
                self.database.execute("UPDATE oj_user SET nickname='Unexpected overwrite' WHERE id=99001;")
                self.run_cli(*args, '--reference', baseline, '--output', changed)
                failure = self.run_cli('verify', '--before', baseline, '--after', changed, '--allow-new', expected=1)
                self.assertEqual(failure['error'], 'CHECKPOINT_ROWS_CHANGED')
            finally:
                self.database.execute('ALTER TABLE oj_user DROP COLUMN t26_checkpoint_extra; DELETE FROM oj_user WHERE id=99001;')


if __name__ == '__main__':
    unittest.main()
