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
