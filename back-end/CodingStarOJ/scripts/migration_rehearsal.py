"""Private migration checkpoints and offline recovery. Never restores an old dump over accepted writes."""
import argparse
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re
import subprocess
import urllib.error
import urllib.parse
import urllib.request
import uuid

from user_service_database import Database, TABLES, identifier, literal, load_environment, required

FORMAT = 'codingstar-checkpoint-v1'
HISTORY_TABLES = {
    'oj_user', 'oj_problem', 'oj_knowledge_tag', 'oj_problem_tag', 'oj_problem_favorite',
    'oj_problem_solution', 'oj_test_case', 'oj_contest', 'oj_contest_problem', 'oj_contest_registration',
    'oj_submission', 'oj_submission_case', 'oj_ai_problem_generation', 'oj_ai_test_generation',
    'oj_ai_test_input_candidate', 'oj_ai_generation_call',
}
AI_TRANSITION_FIELDS = {'status', 'stage', 'error_message', 'started_at', 'finished_at', 'lease_owner', 'lease_until'}
PENDING = """((s.evaluation_version IS NULL AND s.status IN
    ('QUEUED','COMPILING','RUNNING','WAITING_DISPATCH','WAITING_REJUDGE','RETRY_PENDING'))
    OR (s.evaluation_version IS NOT NULL AND s.status IN ('QUEUED','COMPILING','RUNNING')
      AND NOT EXISTS(SELECT 1 FROM oj_judge_task t WHERE t.submission_id=s.id AND t.evaluation_round=s.rejudge_round)))"""
PENDING_FROM = '''FROM oj_submission s LEFT JOIN oj_user u ON u.id=s.user_id
    LEFT JOIN oj_problem p ON p.id=s.problem_id
    LEFT JOIN oj_contest c ON c.id=s.contest_id
    LEFT JOIN oj_contest_problem cp ON cp.contest_id=s.contest_id AND cp.problem_id=s.problem_id'''
PENDING_FINGERPRINT = '''SHA2(CAST(JSON_ARRAY(s.id,s.user_id,s.problem_id,s.problem_key,s.language,s.source_code,
    s.status,s.verdict,s.contest_id,s.rejudge_round,s.test_submission,s.created_at,s.started_at,s.finished_at,
    s.score,s.score_computed_at,s.compile_output,s.runtime_message,s.evaluation_version,
    s.evaluation_scoring_policy,s.evaluation_problem_score,u.id,p.problem_key,c.scoring_mode,c.start_at,c.end_at,cp.id,cp.score)
    AS CHAR CHARACTER SET utf8mb4),256)'''


def problem_url(value):
    try:
        parsed = urllib.parse.urlsplit(value)
        port = parsed.port
    except ValueError:
        raise ValueError('PROBLEM_URL_MUST_BE_LOOPBACK_HTTP') from None
    if (parsed.scheme != 'http' or parsed.hostname not in ('127.0.0.1', '::1') or parsed.username
            or parsed.password or parsed.query or parsed.fragment or parsed.path not in ('', '/')
            or port is None or not 1 <= port <= 65535):
        raise ValueError('PROBLEM_URL_MUST_BE_LOOPBACK_HTTP')
    return value.rstrip('/')


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def supports_limit_policy(data):
    limits = data.get('languageLimits')
    if data['schemaVersion'] == 1:
        return limits is None
    if data['schemaVersion'] != 2 or not isinstance(limits, dict):
        return False
    required_languages = {'CPP17', *data['problem']['supportedLanguages'],
                          *(reference['language'] for reference in data['referenceSolutions'])}
    return required_languages <= limits.keys() and all(
        isinstance(budget, dict) and all(type(budget.get(key)) is int and budget[key] > 0
                                         for key in ('timeLimitMs', 'memoryLimitMb'))
        for budget in limits.values())


def bind_pending(database, endpoint, migration_id):
    """Recover pre-durable work. Retain fixed versions; never rebind completed or leased work."""
    rows = json_rows(database, '''SELECT JSON_OBJECT('id',s.id,'problemId',s.problem_id,'key',s.problem_key,
        'language',s.language,'round',s.rejudge_round,'status',s.status,'contestId',s.contest_id,
        'score',cp.score,'mode',c.scoring_mode,'boundVersion',s.evaluation_version,
        'boundPolicy',s.evaluation_scoring_policy,'boundScore',s.evaluation_problem_score,'fingerprint',''' + PENDING_FINGERPRINT + ''',
        'identityValid',u.id IS NOT NULL AND p.problem_key=s.problem_key,
        'contestValid',s.contest_id IS NULL OR (s.evaluation_version IS NOT NULL AND c.id IS NOT NULL
          AND s.evaluation_scoring_policy IN ('CONTEST_ICPC_V1','CONTEST_IOI_HIDDEN_V1')
          AND s.evaluation_problem_score BETWEEN 1 AND 100000) OR (s.evaluation_version IS NULL AND c.id IS NOT NULL AND cp.id IS NOT NULL
          AND c.scoring_mode IN ('ICPC','IOI') AND cp.score BETWEEN 1 AND 100000
          AND (s.test_submission=1 OR (s.created_at>=c.start_at AND s.created_at<c.end_at))),
        'taskExists',EXISTS(SELECT 1 FROM oj_judge_task t WHERE t.submission_id=s.id AND t.evaluation_round=s.rejudge_round))
        ''' + PENDING_FROM + ' WHERE ' + PENDING + ' ORDER BY s.id;')
    for row in rows:
        if (not row['identityValid'] or not row['contestValid'] or row['taskExists']
                or row['status'] not in ('QUEUED', 'COMPILING', 'RUNNING') or row['round'] is None or row['round'] < 0):
            raise ValueError('PENDING_BINDING_REQUIRES_MANUAL_REVIEW')
    if not rows:
        return dict(bound=0, migrationId=migration_id)
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())
    versions = {}
    for row in rows:
        cache_key = ('fixed', row['boundVersion']) if row['boundVersion'] else ('current', row['key'])
        if cache_key not in versions:
            if len(row['key']) > 64 or not re.fullmatch(r'(?:P[0-9]{5}|[a-z0-9]+(?:-[a-z0-9]+)*)', row['key']):
                raise ValueError('PENDING_PROBLEM_KEY_INVALID')
            if row['boundVersion'] and not re.fullmatch('[a-f0-9]{64}', row['boundVersion']):
                raise ValueError('MIGRATION_SNAPSHOT_INVALID')
            path = '/internal/v1/problems/evaluations/' + row['boundVersion'] if row['boundVersion'] else (
                '/internal/v1/problems/' + row['key'] + '/evaluations')
            request = urllib.request.Request(endpoint + path,
                data=None if row['boundVersion'] else b'{}', headers={'Content-Type': 'application/json', 'X-Internal-Caller': 'oj-submission',
                'X-Internal-Token': required('INTERNAL_SUBMISSION_TOKEN'), 'X-Request-Id': migration_id})
            try:
                with opener.open(request, timeout=30) as response:
                    body = response.read(128 * 1024 * 1024 + 1)
                    if len(body) > 128 * 1024 * 1024:
                        raise ValueError('MIGRATION_SNAPSHOT_TOO_LARGE')
                    reply = json.loads(body)
                    if response.status != 200 or reply.get('code') != 200:
                        raise ValueError('MIGRATION_SNAPSHOT_UNAVAILABLE')
            except (OSError, urllib.error.URLError):
                raise ValueError('MIGRATION_SNAPSHOT_UNAVAILABLE') from None
            evaluation = reply['data']
            if not re.fullmatch('[a-f0-9]{64}', evaluation['evaluationVersion']):
                raise ValueError('MIGRATION_SNAPSHOT_INVALID')
            versions[cache_key] = evaluation
        evaluation = versions[cache_key]
        data = evaluation['data']
        if (data['problem']['problemId'] != row['problemId'] or data['problem']['problemKey'] != row['key']
                or not supports_limit_policy(data) or data['comparisonPolicy'] != 'lines-trailing-whitespace-v1'
                or data['timeLimitMs'] <= 0 or data['memoryLimitMb'] <= 0
                or row['language'] not in data['problem']['supportedLanguages'] or not row['boundVersion'] and not data['referenceSolutions']
                or not data['cases'] or row['contestId'] is not None and not any(not case['sample'] for case in data['cases'])):
            raise ValueError('MIGRATION_SNAPSHOT_INVALID')
        row['version'] = evaluation['evaluationVersion']
        if row['boundVersion'] and row['version'] != row['boundVersion']:
            raise ValueError('MIGRATION_SNAPSHOT_INVALID')
        row['task'] = str(uuid.uuid4())
        row['origin'] = 'EXISTING_FIXED' if row['boundVersion'] else 'MIGRATION_CURRENT'
        row['policy'] = row['boundPolicy'] if row['boundVersion'] else ('LIBRARY_FAIL_FAST_V1' if row['contestId'] is None else (
            'CONTEST_IOI_HIDDEN_V1' if row['mode'] == 'IOI' else 'CONTEST_ICPC_V1'))
        allowed_policies = ('CONTEST_IOI_HIDDEN_V1', 'CONTEST_ICPC_V1') if row['contestId'] is not None else ('LIBRARY_FAIL_FAST_V1',)
        if row['policy'] not in allowed_policies or row['boundVersion'] and row['contestId'] is None and row['boundScore'] is not None:
            raise ValueError('PENDING_BINDING_REQUIRES_MANUAL_REVIEW')
        row['score'] = row['boundScore'] if row['boundVersion'] else row['score']

    commands = ["SET SESSION sql_mode='NO_BACKSLASH_ESCAPES';",
        '''CREATE TEMPORARY TABLE migration_plan(id BIGINT PRIMARY KEY,fingerprint CHAR(64),task_id CHAR(36),
             version CHAR(64),policy VARCHAR(32),score INT,old_status VARCHAR(64),origin VARCHAR(32));
           CREATE TEMPORARY TABLE migration_assert(valid TINYINT NOT NULL CHECK(valid=1));''']
    for row in rows:
        commands.append('INSERT INTO migration_plan VALUES (' + ','.join((str(int(row['id'])), literal(row['fingerprint']),
            literal(row['task']), literal(row['version']), literal(row['policy']),
            str(int(row['score'])) if row['contestId'] is not None else 'NULL', literal(row['status']), literal(row['origin']))) + ');')
    commands.extend(['START TRANSACTION;',
        'SELECT s.id FROM oj_submission s JOIN migration_plan m ON m.id=s.id FOR UPDATE;',
        "INSERT INTO migration_assert SELECT IF((SELECT COUNT(*) " + PENDING_FROM + ' WHERE ' + PENDING + ')=' + str(len(rows)) + ',1,0);',
        'INSERT INTO migration_assert SELECT IF((SELECT COUNT(*) ' + PENDING_FROM + ' JOIN migration_plan m ON m.id=s.id WHERE '
        + PENDING_FINGERPRINT + '=m.fingerprint)=' + str(len(rows)) + ',1,0);',
        'INSERT INTO migration_assert SELECT IF((SELECT COUNT(*) FROM oj_judge_task t JOIN migration_plan m ON t.submission_id=m.id'
        + ' JOIN oj_submission s ON s.id=m.id WHERE t.evaluation_round=s.rejudge_round)=0,1,0);',
        'INSERT INTO migration_assert SELECT IF((SELECT COUNT(*) FROM oj_problem_evaluation e JOIN migration_plan m ON m.version=e.evaluation_version'
        + ' JOIN oj_submission s ON s.id=m.id WHERE e.problem_id=s.problem_id AND SHA2(e.data_json,256)=m.version)='
        + str(len(rows)) + ',1,0);',
        '''INSERT INTO oj_judge_task(id,submission_id,evaluation_round,state,next_dispatch_at,created_at,updated_at)
            SELECT m.task_id,s.id,s.rejudge_round,'WAITING_DISPATCH',CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6)
            FROM migration_plan m JOIN oj_submission s ON s.id=m.id;''',
        '''INSERT INTO oj_judge_execution_audit(task_id,evaluation_round,attempt,event_type,request_key,reason,created_at)
            SELECT m.task_id,s.rejudge_round,0,'MIGRATION_BOUND',''' + literal(migration_id) + ''',
              JSON_OBJECT('source',m.origin,'version',m.version,'previousStatus',m.old_status),CURRENT_TIMESTAMP(6)
            FROM migration_plan m JOIN oj_submission s ON s.id=m.id;''',
        '''DELETE c FROM oj_submission_case c JOIN migration_plan m ON m.id=c.submission_id;
            UPDATE oj_submission s JOIN migration_plan m ON m.id=s.id SET s.evaluation_version=m.version,
              s.evaluation_scoring_policy=m.policy,s.evaluation_problem_score=m.score,s.status='WAITING_DISPATCH',
              s.verdict='PENDING',s.score=NULL,s.score_computed_at=NULL,s.started_at=NULL,s.finished_at=NULL,
              s.compile_output=NULL,s.runtime_message=NULL;
            COMMIT;'''])
    try:
        database.execute('\n'.join(commands))
    except RuntimeError as error:
        raise ValueError('PENDING_BINDING_CONFLICT') from error
    return dict(bound=len(rows), migrationId=migration_id,
                newBindings=sum(row['origin'] == 'MIGRATION_CURRENT' for row in rows),
                retainedBindings=sum(row['origin'] == 'EXISTING_FIXED' for row in rows))


def checkpoint_file(path):
    value = json.loads(path.read_text(encoding='utf-8'))
    if value.get('format') != FORMAT or value.get('scope') not in ('all', 'history'):
        raise ValueError('CHECKPOINT_FORMAT_INVALID')
    identifier(value['database'])
    if not value['tables']:
        raise ValueError('CHECKPOINT_FORMAT_INVALID')
    for table, item in value['tables'].items():
        if (table not in TABLES or not item['columns'] or not item['primaryKey']
                or len(set(item['columns'])) != len(item['columns'])
                or len(set(item['primaryKey'])) != len(item['primaryKey'])):
            raise ValueError('CHECKPOINT_FORMAT_INVALID')
        for column in item['columns']:
            identifier(column)
        if not set(item['primaryKey']).issubset(item['columns']):
            raise ValueError('CHECKPOINT_FORMAT_INVALID')
        for key, digest in item['rows'].items():
            identity = json.loads(key)
            if (not isinstance(identity, list) or len(identity) != len(item['primaryKey'])
                    or not re.fullmatch('[a-f0-9]{64}', digest)):
                raise ValueError('CHECKPOINT_FORMAT_INVALID')
    return value


def json_rows(database, query):
    return [json.loads(line) for line in database.execute(query).decode('utf-8').splitlines() if line]


def checkpoint(database, scope, reference=None):
    """One consistent snapshot for all row hashes; values never leave MySQL in plaintext."""
    metadata = json_rows(database, """
        SELECT JSON_OBJECT('table',table_name,'column',column_name,'type',column_type,
          'nullable',is_nullable,'default',column_default,'collation',collation_name)
        FROM information_schema.columns WHERE table_schema=
        """ + literal(database.name) + ' ORDER BY table_name,ordinal_position;')
    schemas = {}
    for column in metadata:
        if column['table'] not in TABLES:
            raise ValueError('SCHEMA_UNKNOWN_TABLES')
        schemas.setdefault(column['table'], []).append(column)
    keys = {}
    for key in json_rows(database, """
        SELECT JSON_OBJECT('table',table_name,'column',column_name)
        FROM information_schema.key_column_usage WHERE constraint_name='PRIMARY' AND table_schema=
        """ + literal(database.name) + ' ORDER BY table_name,ordinal_position;'):
        keys.setdefault(key['table'], []).append(key['column'])
    if reference and (reference['database'], reference['scope']) != (database.name, scope):
        raise ValueError('CHECKPOINT_TARGET_MISMATCH')
    names = reference['tables'] if reference else {name: None for name in schemas if scope == 'all' or name in HISTORY_TABLES}
    result = dict(format=FORMAT, database=database.name, scope=scope, capturedAt=datetime.now(timezone.utc).isoformat(),
                  observedTables=len(schemas), schemaHash=hashlib.sha256(json.dumps(metadata, sort_keys=True).encode()).hexdigest(), tables={})
    queries = ['SET SESSION TRANSACTION ISOLATION LEVEL REPEATABLE READ; START TRANSACTION WITH CONSISTENT SNAPSHOT;']
    for table, previous in names.items():
        if table not in schemas or not keys.get(table):
            raise ValueError('CHECKPOINT_TABLES_MISSING')
        available = [item['column'] for item in schemas[table]]
        columns = previous['columns'] if previous else available
        if not set(columns).issubset(available) or previous and previous['primaryKey'] != keys[table]:
            raise ValueError('CHECKPOINT_COLUMNS_CHANGED_USE_REFERENCE')
        if scope == 'history' and table in ('oj_ai_problem_generation', 'oj_ai_test_generation') and not previous:
            columns = [column for column in columns if column not in AI_TRANSITION_FIELDS]
        where = ''
        if scope == 'history' and table == 'oj_submission':
            where = " WHERE status IN ('FINISHED','FAILED')"
        elif scope == 'history' and table == 'oj_submission_case':
            where = " WHERE submission_id IN (SELECT id FROM oj_submission WHERE status IN ('FINISHED','FAILED'))"
        fields = ','.join('`' + identifier(column) + '`' for column in columns)
        primary = ','.join('`' + identifier(column) + '`' for column in keys[table])
        result['tables'][table] = dict(columns=columns, primaryKey=keys[table], rows={})
        queries.append("SELECT JSON_OBJECT('table'," + literal(table) + ",'key',JSON_ARRAY(" + primary
                       + "),'hash',SHA2(CAST(JSON_ARRAY(" + fields + ") AS CHAR CHARACTER SET utf8mb4),256)) FROM `"
                       + table + '`' + where + ' ORDER BY ' + primary + ';')
    queries.append('COMMIT;')
    for row in json_rows(database, '\n'.join(queries)):
        key = json.dumps(row['key'], ensure_ascii=True, separators=(',', ':'))
        result['tables'][row['table']]['rows'][key] = row['hash']
    if not result['tables']:
        raise ValueError('CHECKPOINT_FORMAT_INVALID')
    return result


def verify(before, after, allow_new=False):
    if (before['database'], before['scope']) != (after['database'], after['scope']):
        raise ValueError('CHECKPOINT_TARGET_MISMATCH')
    preserved = additional = 0
    if not set(before['tables']).issubset(after['tables']):
        raise ValueError('CHECKPOINT_TABLES_MISSING')
    for name, expected in before['tables'].items():
        actual = after['tables'][name]
        if (expected['columns'], expected['primaryKey']) != (actual['columns'], actual['primaryKey']):
            raise ValueError('CHECKPOINT_COLUMNS_CHANGED_USE_REFERENCE')
        if any(actual['rows'].get(key) != digest for key, digest in expected['rows'].items()):
            raise ValueError('CHECKPOINT_ROWS_CHANGED')
        preserved += len(expected['rows'])
        additional += len(actual['rows']) - len(expected['rows'])
    additional += sum(len(rows['rows']) for table, rows in after['tables'].items() if table not in before['tables'])
    if additional and not allow_new:
        raise ValueError('CHECKPOINT_NEW_ROWS_REQUIRE_ALLOW_NEW')
    return dict(preservedRows=preserved, additionalRows=additional, tables=len(before['tables']))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    actions = parser.add_subparsers(dest='action', required=True)
    comparison = actions.add_parser('verify', help='Compare two private checkpoint files without connecting to a database')
    comparison.add_argument('--before', type=Path, required=True)
    comparison.add_argument('--after', type=Path, required=True)
    comparison.add_argument('--allow-new', action='store_true')
    capture = actions.add_parser('checkpoint', help='Export private ID/hash evidence while all writers are stopped')
    capture.add_argument('--env-file', type=Path, required=True)
    capture.add_argument('--output', type=Path, required=True)
    capture.add_argument('--scope', choices=['all', 'history'], default='all')
    capture.add_argument('--reference', type=Path, help='Project onto the original columns across additive schema changes')
    capture.add_argument('--offline', action='store_true', required=True, help='All application writers have already been stopped')
    binding = actions.add_parser('bind-pending', help='Bind pre-durable pending submissions to explicit migration-time snapshots')
    binding.add_argument('--env-file', type=Path, required=True)
    binding.add_argument('--problem-url', required=True)
    binding.add_argument('--migration-id', required=True)
    binding.add_argument('--offline', action='store_true', required=True,
                         help='Only the isolated problem snapshot API is running, with all background writers disabled')
    args = parser.parse_args()
    try:
        if args.action == 'verify':
            result = verify(checkpoint_file(args.before), checkpoint_file(args.after), args.allow_new)
        else:
            endpoint = problem_url(args.problem_url) if args.action == 'bind-pending' else None
            if endpoint:
                try:
                    if str(uuid.UUID(args.migration_id)) != args.migration_id:
                        raise ValueError()
                except ValueError:
                    raise ValueError('MIGRATION_ID_INVALID') from None
            load_environment(args.env_file)
            database = Database()
            database.arguments.append('--raw')
            if endpoint:
                result = bind_pending(database, endpoint, args.migration_id)
            else:
                reference = checkpoint_file(args.reference) if args.reference else None
                snapshot = checkpoint(database, args.scope, reference)
                args.output.parent.mkdir(parents=True, exist_ok=True)
                with args.output.open('x', encoding='utf-8') as output:
                    json.dump(snapshot, output, indent=2)
                result = dict(tables=len(snapshot['tables']), rows=sum(len(table['rows']) for table in snapshot['tables'].values()), observedTables=snapshot['observedTables'])
        print(json.dumps(dict(status='passed', **result)))
        return 0
    except (OSError, ValueError, KeyError, TypeError, AttributeError, RuntimeError, subprocess.TimeoutExpired) as error:
        # Only our fixed codes cross the CLI; malformed file content and OS errors stay private.
        code = str(error) if re.fullmatch('[A-Z][A-Z_]+', str(error)) else 'CHECKPOINT_INVALID'
        detail = {}
        database_code = re.search(r'error code (\d+)\b', str(error.__cause__ or error))
        if database_code:
            detail['databaseErrorCode'] = int(database_code[1])
        print(json.dumps(dict(status='failed', error=code, **detail)))
        return 1


if __name__ == '__main__':
    raise SystemExit(main())
