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
