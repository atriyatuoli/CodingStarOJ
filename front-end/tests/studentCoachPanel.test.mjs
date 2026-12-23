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

test('save or skip a prediction separately from confirming the current run', async t => {
  const session = { id: 'mine', submissionId: 46, status: 'READY', candidateId: 'dist1-one', candidateInput: '4' };
  const writes = [];
  t.mock.method(globalThis, 'fetch', async (path, options) => {
    if (path.endsWith('/eligibility')) return result({ available: true, sessionId: 'mine' });
    if (path.endsWith('/csrf')) return result({ headerName: 'X-CSRF-TOKEN', token: 'test' });
    if (path.endsWith('/mine')) return result(session);
    const body = JSON.parse(options.body);
    writes.push(body);
    if (path.endsWith('/prediction')) session.prediction = body.prediction;
    else if (body.action === 'RUN') Object.assign(session, { actualOutput: '2', expectedOutput: '1', verified: true });
    return result({ id: 'mine' });
  });
  const originalWindow = globalThis.window;
  globalThis.window = { clearTimeout, setTimeout };
  const root = node('root');
  const app = renderer.createApp(StudentCoachPanel, { submissionId: 46, learningEligible: true });
  t.after(() => { app.unmount(); globalThis.window = originalWindow; });
  app.mount(root);
  await setImmediate();
  const button = text => contents(root).find(item => item.type === 'button' && item.text === text);
  assert.ok(button('给我一个自测例子').props.disabled);
  assert.ok(!button('运行这个例子'));
  const input = contents(root).find(item => item.type === 'textarea');
  input.props.onInput({ target: { value: '3' } });
  await setImmediate();
  await button('保存预测').props.onClick();
  await setImmediate();
  assert.deepEqual(writes, [{ candidateId: 'dist1-one', prediction: '3' }]);
  await button('跳过预测').props.onClick();
  await setImmediate();
  assert.deepEqual(writes[1], { candidateId: 'dist1-one', prediction: '' });
  await button('运行这个例子').props.onClick();
  await setImmediate();
  assert.equal(writes.length, 3);
  assert.equal(writes[2].action, 'RUN');
  assert.deepEqual(contents(root).filter(item => item.type === 'pre').map(item => item.text), ['4','已跳过','2','1']);
});

test('ordinary WA with only a student run keeps the prediction but never offers a verified explanation', async t => {
  const session = {
    id: 'mine', submissionId: 46, status: 'READY', candidateId: 'ordinary', candidateInput: '3\n4 6 4',
    prediction: '2', runRequested: true, actualOutput: '4\n', expectedOutput: null, verified: false,
  };
  t.mock.method(globalThis, 'fetch', async (path, options) => {
    assert.equal(options.method ?? 'GET', 'GET');
    if (path.endsWith('/eligibility')) return result({ available: true, sessionId: 'mine' });
    if (path.endsWith('/mine')) return result(session);
    throw Error('unexpected request: ' + path);
  });
  const originalWindow = globalThis.window;
  globalThis.window = { clearTimeout, setTimeout };
  const root = node('root');
  const app = renderer.createApp(StudentCoachPanel, { submissionId: 46, learningEligible: true });
  t.after(() => { app.unmount(); globalThis.window = originalWindow; });
  app.mount(root);
  await setImmediate();
  const items = contents(root);
  assert.deepEqual(items.filter(item => item.type === 'pre').map(item => item.text), ['3\n4 6 4', '2', '4\n']);
  assert.deepEqual(items.filter(item => item.type === 'strong').map(item => item.text),
    ['自测输入', '我的预测', '本人实际输出']);
  for (const label of ['解释这次差异', '运行这个例子', '保存预测']) {
    assert.equal(items.some(item => item.type === 'button' && item.text === label), false);
  }
});
