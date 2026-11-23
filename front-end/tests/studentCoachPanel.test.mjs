import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { setImmediate } from 'node:timers/promises';
import test from 'node:test';
import { createRenderer } from 'vue';
import { compileScript, parse } from 'vue/compiler-sfc';
import ts from 'typescript';

const compile = (source) => ts.transpileModule(source, {
  compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 }
}).outputText;
const moduleUrl = (code) => 'data:text/javascript;base64,' + Buffer.from(code).toString('base64');
const client = await readFile(new URL('../src/api/client.ts', import.meta.url), 'utf8');
const panel = await readFile(new URL('../src/components/StudentCoachPanel.vue', import.meta.url), 'utf8');
const { descriptor } = parse(panel, { filename: 'StudentCoachPanel.vue' });
const component = compileScript(descriptor, { id: 'coach', inlineTemplate: true }).content;
const { default: StudentCoachPanel } = await import(moduleUrl(compile(component)
  .replaceAll(/(['"])vue\1/g, JSON.stringify(import.meta.resolve('vue')))
  .replace("'../api/client'", JSON.stringify(moduleUrl(compile(client))))));

/** Render Vue's public component tree in memory to inspect labels and click buttons. */
const node = (type, text = '') => ({ type, text, props: {}, children: [], parent: null });
const renderer = createRenderer({
  createElement: node, createText: text => node('text', text), createComment: () => node('comment'),
  setText: (item, text) => { item.text = text; },
  setElementText: (item, text) => { item.text = text; item.children = []; },
  parentNode: item => item.parent,
  nextSibling: item => item.parent?.children[item.parent.children.indexOf(item) + 1] ?? null,
  insert: (child, parent, anchor) => {
    parent.children.splice(anchor ? parent.children.indexOf(anchor) : parent.children.length, 0, child);
    child.parent = parent;
  },
  remove: child => { child.parent.children.splice(child.parent.children.indexOf(child), 1); },
  patchProp: (item, key, previous, value) => { item.props[key] = value; }
});
const contents = item => [item, ...item.children.flatMap(contents)];
const result = data => new Response(JSON.stringify({ code: 200, message: 'ok', data }));

test('the owner can delete an old coach session after a rejudge without loading its history or offering study actions', async t => {
  const requests = [];
  let retained = true;
  t.mock.method(globalThis, 'fetch', async (path, options) => {
    requests.push([path, options.method ?? 'GET']);
    if (path.endsWith('/eligibility')) return result({ available: false, sessionId: retained ? 'old' : null });
    if (path.endsWith('/csrf')) return result({ headerName: 'X-CSRF-TOKEN', token: 'test' });
    if (path.endsWith('/old') && options.method === 'DELETE') { retained = false; return result(null); }
    throw Error('unexpected request: ' + path);
  });
  const originalWindow = globalThis.window;
  globalThis.window = { clearTimeout, setTimeout };
  const root = node('root');
  const app = renderer.createApp(StudentCoachPanel, { submissionId: 46, learningEligible: false });
  t.after(() => { app.unmount(); globalThis.window = originalWindow; });
  app.mount(root);
  await setImmediate();
  const buttons = () => contents(root).filter(item => item.type === 'button');
  assert.deepEqual(buttons().map(item => item.text), ['撤回授权并删除记录']);
  buttons()[0].props.onClick();
  await setImmediate();
  await buttons().find(item => item.text === '确认删除').props.onClick();
  await setImmediate();
  assert.equal(contents(root).some(item => item.type === 'section'), false);
  assert.deepEqual(requests.filter(([path]) => path.endsWith('/old')), [['/api/coach/sessions/old', 'DELETE']]);
});
