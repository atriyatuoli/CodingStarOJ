import assert from 'node:assert/strict';
import test from 'node:test';
import { readFile } from 'node:fs/promises';
import { createPinia, setActivePinia } from 'pinia';
import ts from 'typescript';

const moduleUrl = source => 'data:text/javascript;base64,' + Buffer.from(source).toString('base64');
const compileModule = async (path, imports = {}) => {
  const source = await readFile(new URL(path, import.meta.url), 'utf8');
  let compiled = ts.transpileModule(source, {
    compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 }
  }).outputText;
  for (const [name, url] of Object.entries(imports)) compiled = compiled.replaceAll(`'${name}'`, JSON.stringify(url));
  return moduleUrl(compiled);
};
const authModule = moduleUrl(`import {defineStore} from ${JSON.stringify(import.meta.resolve('pinia'))};
  export const useAuthStore = defineStore('auth', {state: () => ({sessionRevision: 0})});`);
const { useAuthStore } = await import(authModule);
const { useProblemTagCatalogStore } = await import(await compileModule('../src/stores/problemTagCatalog.ts', {
  pinia: import.meta.resolve('pinia'), vue: import.meta.resolve('vue'), './auth': authModule,
  '../api/client': await compileModule('../src/api/client.ts')
}));
const success = data => Response.json({ code: 200, data, message: 'ok' });

test('saving a tag discards the cached catalog in the same session', async context => {
  setActivePinia(createPinia());
  const catalog = useProblemTagCatalogStore();
  const request = context.mock.method(globalThis, 'fetch', async () => success([{ code: 'SORT' }]));
  request.mock.mockImplementationOnce(async () => success([]));
  await catalog.load();
  catalog.invalidate();
  await catalog.load();
  assert.equal(request.mock.callCount(), 2);
  assert.deepEqual(catalog.tags, [{ code: 'SORT' }]);
});

test('two consumers share one request and reuse a successfully loaded empty catalog', async context => {
  setActivePinia(createPinia());
  const requests = [];
  context.mock.method(globalThis, 'fetch', path => new Promise(resolve => requests.push({ path, resolve })));
  const catalog = useProblemTagCatalogStore();
  const first = catalog.load();
  const second = useProblemTagCatalogStore().load();
  assert.equal(catalog.status, 'loading');
  assert.deepEqual(requests.map(request => request.path), ['/api/problem-tags']);
  requests[0].resolve(success([]));
  await Promise.all([first, second]);
  assert.equal(catalog.status, 'ready');
  assert.deepEqual(catalog.tags, []);
  await catalog.load();
  assert.equal(requests.length, 1);
});

test('a failed catalog displays its error and the next load can recover', async context => {
  setActivePinia(createPinia());
  const tag = { code: 'sort', category: 'ALGORITHM', displayName: '排序' };
  const request = context.mock.method(globalThis, 'fetch', async () => success([tag]));
  request.mock.mockImplementationOnce(async () => Response.json({ code: 503, message: '知识点暂不可用', data: null }));
  const catalog = useProblemTagCatalogStore();
  await catalog.load();
  assert.equal(catalog.status, 'error');
  assert.equal(catalog.error, '知识点暂不可用');
  const retry = catalog.load();
  assert.equal(catalog.error, '');
  await retry;
  assert.equal(catalog.status, 'ready');
  assert.deepEqual(catalog.tags, [tag]);
});

test('changing session clears the catalog and late responses cannot disturb the new request', async context => {
  setActivePinia(createPinia());
  const requests = [];
  context.mock.method(globalThis, 'fetch', () => new Promise(resolve => requests.push(resolve)));
  const catalog = useProblemTagCatalogStore();
  const auth = useAuthStore();
  const previous = catalog.load();
  auth.sessionRevision++;
  assert.equal(catalog.status, 'idle');
  const current = catalog.load();
  requests[0](success([{ code: 'old' }]));
  await previous;
  const duplicate = catalog.load();
  assert.equal(requests.length, 2);
  assert.deepEqual(catalog.tags, []);
  assert.equal(catalog.status, 'loading');
  requests[1](success([{ code: 'current' }]));
  await Promise.all([current, duplicate]);
  assert.deepEqual(catalog.tags, [{ code: 'current' }]);
  auth.sessionRevision++;
  assert.deepEqual(catalog.tags, []);
  assert.equal(catalog.status, 'idle');
});
