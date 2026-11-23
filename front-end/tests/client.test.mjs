import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { randomUUID } from 'node:crypto';
import test from 'node:test';
import ts from 'typescript';

const source = await readFile(new URL('../src/api/client.ts', import.meta.url), 'utf8');
const compiled = ts.transpileModule(source, {
  compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 }
}).outputText;

async function client(t, fetch) {
  t.mock.method(globalThis, 'fetch', fetch);
  return import(`data:text/javascript;base64,${Buffer.from(compiled).toString('base64')}#${randomUUID()}`);
}

function response(data, code = 200, message = 'success') {
  return new Response(JSON.stringify({ code, message, data }), { status: code });
}

test('a lost contest command response keeps its operation key and accepted remains processing', async (t) => {
  const keys = [];
  const api = await client(t, async (path, options) => {
    if (path === '/api/auth/csrf') return response({ headerName: 'X-CSRF-TOKEN', token: 'token' });
    keys.push(options.headers.get('Idempotency-Key'));
    if (keys.length === 1) throw new TypeError('response lost');
    return new Response(JSON.stringify({ code: 200, message: 'success', data: {
      contestId: 9, status: 'DRAFT', operation: { operationId: keys.at(-1), state: 'PREPARING', effective: false }
    } }), { status: 202 });
  });
  const send = api.createContestCommandSender();
  await assert.rejects(send('publish', 9));
  const accepted = await send('publish', 9);
  assert.equal(keys[0], keys[1]);
  assert.equal(accepted.status, 'DRAFT');
  assert.equal(accepted.operation.effective, false);
  await send('cancel', 10);
  assert.notEqual(keys[1], keys[2]);
});

test('coach creation binds consent to the exact disclosure shown and changing it starts a new consent attempt', async (t) => {
  const attempts = [];
  const api = await client(t, async (path, options) => {
    if (path === '/api/auth/csrf') return response({ headerName: 'X-CSRF-TOKEN', token: 'test' });
    assert.equal(path, '/api/coach/submissions/42/sessions');
    attempts.push(JSON.parse(options.body));
    if (attempts.length <= 2) throw new TypeError('response lost');
    return response({ id: 'session-id', taskId: 'task-id' });
  });
  const sender = api.createCoachCommandSender(42);
  await assert.rejects(sender.start('供应商 A 数据政策 v1', 1770000000000));
  await assert.rejects(sender.start('供应商 A 数据政策 v1', 1770000000005));
  await sender.start('供应商 A 数据政策 v2', 1770000000010);
  assert.equal(attempts[0].providerDisclosure, '供应商 A 数据政策 v1');
  assert.equal(attempts[2].providerDisclosure, '供应商 A 数据政策 v2');
  assert.equal(attempts[2].consent, true);
  assert.match(attempts[0].requestId, /^1770000000000_[\da-f-]{36}$/);
  assert.equal(attempts[0].requestId, attempts[1].requestId);
  assert.match(attempts[2].requestId, /^1770000000010_[\da-f-]{36}$/);
});

test('evaluation changes retain their key after a lost response and expose acceptance separately from effect', async (t) => {
  const keys = [];
  const api = await client(t, async (path, options) => {
    if (path === '/api/auth/csrf') return response({ headerName: 'X-CSRF-TOKEN', token: 'token' });
    keys.push(JSON.parse(options.body).operationId);
    if (keys.length === 1) throw new TypeError('response lost');
    return new Response(JSON.stringify({ code: 200, message: 'success', data: {
      caseIndex: 4, operation: { operationId: keys.at(-1), effective: false, rejudgeComplete: false }
    } }), { status: 202 });
  });
  const send = api.createEvaluationChangeSender();
  const write = (key) => api.createProblemTestCase('sum', { inputData: '4 5', operationId: key });
  await assert.rejects(send('add:sum:4 5', write));
  const accepted = await send('add:sum:4 5', write);
  assert.equal(keys[0], keys[1]);
  assert.equal(accepted.operation.effective, false);
  assert.equal(accepted.operation.rejudgeComplete, false);
  await send('add:sum:4 5', write);
  assert.notEqual(keys[1], keys[2]);
});

test('a lost submission response preserves its key for an explicit retry and success starts a new intent', async (t) => {
  const keys = [];
  const api = await client(t, async (path, options) => {
    if (path === '/api/auth/csrf') return response({ headerName: 'X-CSRF-TOKEN', token: 'token' });
    const body = JSON.parse(options.body);
    keys.push(body.idempotencyKey);
    if (keys.length === 1) throw new TypeError('response lost');
    return response({ submissionId: 7, status: 'WAITING_DISPATCH' });
  });
  const submit = api.createSubmissionSender();
  await assert.rejects(submit('a-plus-b', 'CPP17', 'code', 3));
  assert.equal(keys.length, 1);
  assert.equal((await submit('a-plus-b', 'CPP17', 'code', 3)).submissionId, 7);
  await submit('a-plus-b', 'CPP17', 'code', 3);
  assert.equal(keys[0], keys[1]);
  assert.notEqual(keys[1], keys[2]);
});

test('editing a failed submission or changing its contest creates a new request key', async (t) => {
  const keys = [];
  const api = await client(t, async (path, options) => {
    if (path === '/api/auth/csrf') return response({ headerName: 'X-CSRF-TOKEN', token: 'token' });
    keys.push(JSON.parse(options.body).idempotencyKey);
    return response(null, 503, 'SUBMISSION_CAPACITY_EXCEEDED');
  });
  const submit = api.createSubmissionSender();
  await assert.rejects(submit('a-plus-b', 'CPP17', 'code'));
  await assert.rejects(submit('a-plus-b', 'CPP17', 'edited'));
  await assert.rejects(submit('a-plus-b', 'CPP17', 'edited', 3));
  assert.equal(new Set(keys).size, 3);
});

test('concurrent writes share token loading and send credentials and the server header', async (t) => {
  let tokens = 0;
  let writes = 0;
  const api = await client(t, async (path, options) => {
    assert.equal(options.credentials, 'include');
    if (path === '/api/auth/csrf') {
      tokens++;
      return response({ headerName: 'X-CSRF-TOKEN', token: 'initial' });
    }
    writes++;
    assert.equal(options.headers.get('X-CSRF-TOKEN'), 'initial');
    return response(true);
  });
  await Promise.all([api.registerForContest(1), api.registerForContest(2)]);
  assert.equal(tokens, 1);
  assert.equal(writes, 2);
});

test('login and logout refresh tokens before subsequent writes', async (t) => {
  let expected = 'anonymous';
  const api = await client(t, async (path, options) => {
    if (path === '/api/auth/csrf') return response({ headerName: 'X-CSRF-TOKEN', token: expected });
    assert.equal(options.headers.get('X-CSRF-TOKEN'), expected);
    if (path === '/api/auth/login') expected = 'authenticated';
    if (path === '/api/auth/logout') expected = 'logged-out';
    return response({ username: 'student' });
  });
  await api.login({ username: 'student', password: 'fixture-password' });
  await api.registerForContest(1);
  await api.logout();
  await api.registerForContest(2);
  assert.equal(expected, 'logged-out');
});

test('a rejected mutation is never replayed and a later deliberate write refreshes the token', async (t) => {
  let tokens = 0;
  let writes = 0;
  const api = await client(t, async (path) => {
    if (path === '/api/auth/csrf') return response({ headerName: 'X-CSRF-TOKEN', token: `token-${++tokens}` });
    writes++;
    return writes === 1 ? response(null, 403, 'CSRF token missing or invalid') : response(true);
  });
  await assert.rejects(api.registerForContest(1), { code: 403 });
  assert.equal(writes, 1);
  assert.equal(tokens, 1);
  await api.registerForContest(1);
  assert.equal(writes, 2);
  assert.equal(tokens, 2);
});

test('a failed token request prevents writes and can recover on the next explicit action', async (t) => {
  let tokens = 0;
  let writes = 0;
  const api = await client(t, async (path) => {
    if (path === '/api/auth/csrf') {
      if (++tokens === 1) return response(null, 503, 'Session or identity store unavailable');
      return response({ headerName: 'X-CSRF-TOKEN', token: 'recovered' });
    }
    writes++;
    return response(true);
  });
  await assert.rejects(api.registerForContest(1), { code: 503 });
  assert.equal(writes, 0);
  await api.registerForContest(1);
  assert.equal(writes, 1);
});

test('token prefetch failure does not turn an already successful login into a login failure', async (t) => {
  let tokens = 0;
  const api = await client(t, async (path) => {
    if (path === '/api/auth/csrf') {
      if (++tokens > 1) return response(null, 503, 'Session or identity store unavailable');
      return response({ headerName: 'X-CSRF-TOKEN', token: 'initial' });
    }
    return response({ username: 'student' });
  });
  assert.equal((await api.login({ username: 'student', password: 'fixture-password' })).username, 'student');
});

test('the auth store retains identity until the server confirms logout', async (t) => {
  let logoutAvailable = false;
  t.mock.method(globalThis, 'fetch', async (path) => {
    if (path === '/api/auth/csrf') return response({ headerName: 'X-CSRF-TOKEN', token: 'fixture' });
    if (path === '/api/auth/logout') {
      return logoutAvailable ? response(null) : response(null, 503, 'Session or identity store unavailable');
    }
    return response({ username: 'student', role: 'STUDENT' });
  });
  const apiUrl = `data:text/javascript;base64,${Buffer.from(compiled).toString('base64')}#${randomUUID()}`;
  const storeSource = await readFile(new URL('../src/stores/auth.ts', import.meta.url), 'utf8');
  const storeCode = ts.transpileModule(storeSource, {
    compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 }
  }).outputText.replace("'vue'", JSON.stringify(import.meta.resolve('vue')))
    .replace("'../api/client'", JSON.stringify(apiUrl));
  const { useAuth } = await import(`data:text/javascript;base64,${Buffer.from(storeCode).toString('base64')}`);
  const auth = useAuth();
  await auth.login({ username: 'student', password: 'fixture-password' });
  await assert.rejects(auth.logout(), { code: 503 });
  assert.equal(auth.user.value.username, 'student');
  logoutAvailable = true;
  await auth.logout();
  assert.equal(auth.user.value, null);
});

test('coach confirmation references the server candidate and never sends arbitrary input', async (t) => {
  const calls = [];
  const api = await client(t, async (path, options) => {
    if (path === '/api/auth/csrf') return response({ headerName: 'X-CSRF-TOKEN', token: 'test' });
    calls.push([path, JSON.parse(options.body)]);
    return response({ id: 'session-id' });
  });
  await api.sendCoachAction('session-id', 'RUN', 'operation-id', 'candidate-id');
  assert.deepEqual(calls, [['/api/coach/sessions/session-id/actions', {
    action: 'RUN', requestId: 'operation-id', candidateId: 'candidate-id'
  }]]);
});

test('retrying an unacknowledged coach action preserves its key and the next deliberate hint starts a new task', async (t) => {
  const keys = [];
  const api = await client(t, async (path, options) => {
    if (path === '/api/auth/csrf') return response({ headerName: 'X-CSRF-TOKEN', token: 'test' });
    assert.equal(path, '/api/coach/sessions/session-id/actions');
    const { requestId, action } = JSON.parse(options.body);
    assert.equal(action, 'HINT');
    keys.push(requestId);
    if (keys.length === 1) throw new TypeError('response lost');
    return response({ id: 'session-id', taskId: 'task-id' });
  });
  const sender = api.createCoachCommandSender(42);
  await assert.rejects(sender.act('session-id', 'HINT'));
  await sender.act('session-id', 'HINT');
  await sender.act('session-id', 'HINT');
  assert.ok(keys[0]);
  assert.equal(keys[0], keys[1]);
  assert.notEqual(keys[1], keys[2]);
});
