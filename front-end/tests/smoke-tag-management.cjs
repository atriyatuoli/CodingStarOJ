// Run against the running frontend and gateway, without a session or API mocks.
const assert = require('node:assert/strict');

async function check() {
  const base = process.env.BASE_URL ?? 'http://127.0.0.1:5173';
  for (const [path, expected] of [
    ['/api/problem-tags', 200], ['/api/problem-tags/manage', 401], ['/api/problem-tags/manage/categories', 401]
  ]) {
    const response = await fetch(new URL(path, base), { redirect: 'manual', signal: AbortSignal.timeout(5000) });
    assert.equal(response.status, expected, path + ' returned HTTP ' + response.status);
    assert.equal((await response.json()).code, expected);
    console.log(path, expected);
  }
}

check().catch(error => { console.error(error.message); process.exitCode = 1; });
