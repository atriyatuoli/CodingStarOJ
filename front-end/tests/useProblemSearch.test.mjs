import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { setImmediate } from 'node:timers/promises';
import { createApp, effectScope } from 'vue';
import { createMemoryHistory, createRouter } from 'vue-router';
import ts from 'typescript';

const loadModule = async (path, imports = {}) => {
  const source = await readFile(new URL(path, import.meta.url), 'utf8');
  let compiled = ts.transpileModule(source, {
    compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 }
  }).outputText;
  for (const [name, url] of Object.entries(imports)) {
    compiled = compiled.replaceAll(`'${name}'`, JSON.stringify(url));
  }
  return 'data:text/javascript;base64,' + Buffer.from(compiled).toString('base64');
};
const client = await loadModule('../src/api/client.ts');
const { useProblemSearch } = await import(await loadModule('../src/composables/useProblemSearch.ts', {
  vue: import.meta.resolve('vue'), 'vue-router': import.meta.resolve('vue-router'), '../api/client': client
}));
const response = data => Response.json({ code: 200, data });
const openBank = async (context, url, fetch) => {
  context.mock.method(globalThis, 'fetch', fetch);
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/', component: {} }] });
  await router.push(url);
  const app = createApp({});
  app.use(router);
  const scope = effectScope();
  context.after(() => scope.stop());
  const bank = app.runWithContext(() => scope.run(useProblemSearch));
  await setImmediate();
  return { bank, router };
};

test('opening a filtered bank restores the draft and requests the student catalog', async context => {
  const requests = [];
  const url = '/?keyword=tree&difficulty=HARD&tag=DFS&tag=TREE&favoriteOnly=true&solvedOnly=true';
  const { bank } = await openBank(context, url, async path => {
    requests.push(path);
    return response([{ id: 'P1', title: 'Tree paths' }]);
  });
  assert.deepEqual(requests, ['/api/problems' + url.slice(1)]);
  assert.deepEqual({ ...bank.draft }, {
    keyword: 'tree', difficulty: 'HARD', tagCodes: ['DFS', 'TREE'], favoriteOnly: true, solvedOnly: true
  });
  assert.equal(bank.problems.value[0].id, 'P1');
  assert.equal(bank.pendingChanges.value, false);
});

test('edits and clear stay in the draft until search, and history restores the applied filters', async context => {
  const paths = [];
  const { bank, router } = await openBank(context, '/?keyword=tree&from=course', async path => {
    paths.push(path);
    return response([{ id: path }]);
  });
  bank.draft.difficulty = 'MEDIUM';
  bank.clear();
  bank.draft.tagCodes.push('GRAPH');
  await setImmediate();
  assert.equal(bank.pendingChanges.value, true);
  assert.deepEqual(paths, ['/api/problems?keyword=tree']);
  assert.equal(router.currentRoute.value.query.keyword, 'tree');
  await bank.search();
  await setImmediate();
  assert.equal(router.currentRoute.value.query.from, 'course');
  assert.deepEqual(paths, ['/api/problems?keyword=tree', '/api/problems?tag=GRAPH']);
  assert.equal(bank.pendingChanges.value, false);
  router.back();
  await setImmediate();
  assert.equal(bank.draft.keyword, 'tree');
  assert.deepEqual(bank.draft.tagCodes, []);
  assert.equal(bank.problems.value[0].id, '/api/problems?keyword=tree');
  router.forward();
  await setImmediate();
  assert.deepEqual(bank.draft.tagCodes, ['GRAPH']);
  assert.equal(bank.problems.value[0].id, '/api/problems?tag=GRAPH');
});

test('the latest request owns results, loading and errors, including same-query retries', async context => {
  const requests = [];
  const { bank } = await openBank(context, '/', () => new Promise(resolve => requests.push(resolve)));
  assert.equal(bank.loading.value, true);
  bank.draft.keyword = 'loops';
  void bank.search();
  await setImmediate();
  requests[1](Response.json({ code: 500, message: '搜索暂不可用' }));
  await setImmediate();
  assert.equal(bank.error.value, '搜索暂不可用');
  assert.equal(bank.loading.value, false);
  requests[0](response([{ id: 'stale' }]));
  await setImmediate();
  assert.deepEqual(bank.problems.value, []);
  assert.equal(bank.error.value, '搜索暂不可用');
  const retry = bank.search();
  assert.equal(bank.loading.value, true);
  assert.equal(bank.error.value, '');
  requests[2](response([]));
  await retry;
  assert.deepEqual(bank.problems.value, []);
  assert.equal(bank.loading.value, false);
  assert.equal(bank.error.value, '');
});
