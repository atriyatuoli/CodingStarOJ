import assert from 'node:assert/strict';
import { setImmediate } from 'node:timers/promises';
import test from 'node:test';
import { contents, loadPanel, node, renderer } from './panelRenderer.mjs';

test('switching chat clears the previous submission and loads the selected questions', async t => {
  globalThis.Document = class Document {};
  globalThis.ShadowRoot = class ShadowRoot {};
  t.after(() => { delete globalThis.Document; delete globalThis.ShadowRoot; });
  const panel = await loadPanel('coach/ChatPanel.vue');
  t.mock.method(globalThis, 'fetch', async path => {
    const data = path.endsWith('/chat') ? [{ id: 'a', problemKey: 'A' }, { id: 'b', problemKey: 'B' }]
      : path.includes('preview') ? { statement: 'problem', providerDisclosure: 'local' }
      : [{ seq: 1, status: 'DONE', ask: { question: path.endsWith('/a') ? 'first' : 'second' }, message: 'hint' }];
    return new Response(JSON.stringify({ code: 200, message: 'ok', data }));
  });
  const root = node('root');
  const app = renderer.createApp(panel, { topic: 'A' });
  app.mount(root);
  t.after(() => app.unmount());
  await setImmediate();
  const text = () => contents(root).map(x => x.text).join(' ');
  assert.match(text(), /first/);
  const input = () => contents(root).find(x => x.props['aria-label'] === '提交编号');
  input().value = '41';
  input().props.input({ target: input() });
  await setImmediate();
  assert.equal(input().value, '41');
  contents(root).find(x => x.type === 'button' && x.text.includes('B')).props.onClick();
  await setImmediate();
  assert.match(text(), /second/);
  assert.doesNotMatch(text(), /first/);
  assert.equal(input().value, '');
});

test('an uncertain create or ask can be retried without duplicating the intent', async t => {
  globalThis.Document = class Document {};
  globalThis.ShadowRoot = class ShadowRoot {};
  t.after(() => { delete globalThis.Document; delete globalThis.ShadowRoot; });
  const panel = await loadPanel('coach/ChatPanel.vue');
  const ids = [];
  t.mock.method(globalThis, 'fetch', async (path, opts) => {
    let data = [];
    if (path.includes('preview')) data = { statement: 'p', providerDisclosure: 'local' };
    if (path.endsWith('/csrf')) data = { headerName: 'X-CSRF-TOKEN', token: 'test' };
    if (opts?.body) {
      ids.push(JSON.parse(opts.body).requestId);
      if (ids.length % 2) throw Error('lost');
      data = path.endsWith('/chat') ? { id: 'a', problemKey: 'A' } : null;
    }
    return new Response(JSON.stringify({ code: 200, message: 'ok', data }));
  });
  const root = node('root');
  const app = renderer.createApp(panel, { topic: 'A' });
  app.mount(root);
  t.after(() => app.unmount());
  await setImmediate();
  const input = contents(root).find(x => x.type === 'textarea');
  input.value = 'why';
  input.props.input({ target: input });
  const consent = contents(root).filter(x => x.type === 'input').at(-1);
  consent.checked = true;
  consent.props.change({ target: consent });
  await setImmediate();
  for (let i = 0; i < 3; i++) {
    contents(root).filter(x => x.type === 'form').at(-1).props.onSubmit({ preventDefault() {} });
    await setImmediate();
  }
  assert.equal(ids.length, 4);
  assert.ok(ids[0] && ids[2]);
  assert.deepEqual(ids, [ids[0], ids[0], ids[2], ids[2]]);
});
