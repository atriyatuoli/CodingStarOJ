import assert from 'node:assert/strict';
import { setImmediate } from 'node:timers/promises';
import test from 'node:test';
import { contents, loadPanel, node, renderer } from './panelRenderer.mjs';

const StudentCoachPanel = await loadPanel('coach/StudentCoachPanel.vue');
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
