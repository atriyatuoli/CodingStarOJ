import assert from 'node:assert/strict';
import test from 'node:test';
import { setImmediate } from 'node:timers/promises';
import { createVNode, nextTick } from 'vue';
import { contents, loadPanel, node, renderer } from './panelRenderer.mjs';

const Panel = await loadPanel('problem/ProblemSelfRunPanel.vue');
const response = data => Response.json({ code: 200, message: 'ok', data });
const samples = [
  { index: 1, inputData: '1\n2\n', outputData: '3' },
  { index: 2, inputData: '4\n5\n', outputData: '9' }
];

const mount = context => {
  const root = node('root');
  let props = { problemKey: 'P1', language: 'CPP17', sourceCode: 'source', samples };
  const update = values => {
    props = { ...props, ...values };
    renderer.render(createVNode(Panel, props), root);
  };
  update({});
  const close = () => renderer.render(null, root);
  context.after(close);
  const elements = type => contents(root).filter(item => item.type === type);
  const button = label => elements('button').find(item => item.text.includes(label));
  return { update, close, elements, button, text: () => contents(root).map(item => item.text).join(' ') };
};

test('running from the collapsed panel uses the first public sample once and displays empty output and zero resources', async context => {
  const attempts = [];
  context.mock.method(globalThis, 'fetch', async (path, options) => {
    if (path.endsWith('/csrf')) return response({ headerName: 'X-CSRF-TOKEN', token: 'test' });
    if (path === '/api/problems/P1/self-runs') {
      attempts.push(JSON.parse(options.body));
      return response({ runId: 'r1' });
    }
    assert.equal(path, '/api/problems/P1/self-runs/r1');
    return response({ runId: 'r1', status: 'SUCCEEDED', stdout: '', stderr: 'warning',
      diagnostics: 'details', timeMs: 0, memoryKb: 0 });
  });
  const panel = mount(context);
  panel.update({ language: 'C17' });
  assert.equal(panel.elements('textarea').length, 0);
  const run = panel.button('运行自测').props.onClick;
  run();
  run();
  await setImmediate();
  assert.equal(attempts.length, 1);
  assert.equal(attempts[0].language, 'C17');
  assert.equal(attempts[0].stdin, '1\n2\n');
  assert.equal(panel.elements('textarea').length, 0);
  assert.equal(panel.button('运行结果').props['aria-selected'], true);
  for (const label of ['样例未通过', '（无输出）', 'warning', 'details', '0 ms', '0 KB', '期望输出']) {
    assert.ok(panel.text().includes(label), label);
  }
});

for (const [status, stdout, custom, label, tone] of [
  ['SUCCEEDED', '3  \r\n\n', false, '当前样例通过', 'pass'],
  ['SUCCEEDED', ' 3', false, '输出与期望不符', 'fail'],
  ['RUNTIME_ERROR', '3', false, '运行错误', 'fail'],
  ['COMPILE_ERROR', '', false, '编译错误', 'fail'],
  ['SUCCEEDED', '3', true, '未判定正误', 'info'],
  ['SUCCEEDED', '3\n[输出已截断]', false, '无法比对样例', 'info']
]) {
  test('self-run verdict ' + label, async context => {
    context.mock.method(globalThis, 'fetch', async (path, options) => {
      if (path.endsWith('/csrf')) return response({ headerName: 'X-CSRF-TOKEN', token: 'test' });
      return response(options.method === 'POST' ? { runId: 'r1' } : { runId: 'r1', status, stdout });
    });
    const panel = mount(context);
    if (custom) panel.update({ problemKey: 'P2', samples: [] });
    await nextTick();
    panel.button('运行自测').props.onClick();
    await setImmediate();
    assert.ok(panel.text().includes(label));
    assert.equal(panel.elements('div').find(item => item.props.role === 'status').props.class, 'run-verdict ' + tone);
  });
}

test('loading a sample restores its expected output, editing it survives a language change, and a new problem resets both', async context => {
  const panel = mount(context);
  panel.button('自测').props.onClick();
  await nextTick();
  panel.elements('select')[0].props.onChange({ target: { value: '1' } });
  await nextTick();
  assert.equal(panel.elements('textarea')[0].props.value, '4\n5\n');
  assert.ok(panel.elements('pre').some(item => item.text === '9'));
  panel.elements('textarea')[0].props.onInput({ target: { value: 'custom\n' } });
  panel.update({ language: 'JAVA21' });
  await nextTick();
  assert.equal(panel.elements('textarea')[0].props.value, 'custom\n');
  assert.ok(!panel.text().includes('期望输出'));
  panel.update({ problemKey: 'P2', samples: [] });
  await nextTick();
  assert.equal(panel.elements('textarea').length, 0);
  panel.button('自测').props.onClick();
  await nextTick();
  assert.equal(panel.elements('textarea')[0].props.value, '');
  assert.ok(!panel.text().includes('期望输出'));
});

test('queued runs keep the run button disabled and stop polling when the panel closes', async context => {
  context.mock.timers.enable({ apis: ['setTimeout'] });
  let reads = 0;
  context.mock.method(globalThis, 'fetch', async (path, options) => {
    if (path.endsWith('/csrf')) return response({ headerName: 'X-CSRF-TOKEN', token: 'test' });
    if (options.method === 'POST') return response({ runId: 'r1' });
    return response({ runId: 'r1', status: ++reads === 1 ? 'QUEUED' : 'RUNNING' });
  });
  const panel = mount(context);
  panel.button('运行自测').props.onClick();
  await setImmediate();
  assert.ok(panel.text().includes('排队中'));
  assert.ok(panel.button('运行自测').props.disabled);
  context.mock.timers.tick(5000);
  await setImmediate();
  assert.ok(panel.text().includes('运行中'));
  panel.close();
  context.mock.timers.tick(5000);
  await setImmediate();
  assert.equal(reads, 2);
});

test('an edited program keeps polling its original snapshot and a failed read retries the accepted run', async context => {
  let writes = 0;
  let reads = 0;
  let finishOld;
  context.mock.method(globalThis, 'fetch', async (path, options) => {
    if (path.endsWith('/csrf')) return response({ headerName: 'X-CSRF-TOKEN', token: 'test' });
    if (options.method === 'POST') return response({ runId: String(++writes) });
    if (path.endsWith('/1')) return new Promise(resolve => { finishOld = resolve; });
    if (++reads === 1) throw new TypeError('查询连接中断');
    return response({ runId: '2', status: 'OUTPUT_LIMIT', stdout: 'partial' });
  });
  const panel = mount(context);
  panel.button('运行自测').props.onClick();
  await setImmediate();
  panel.update({ sourceCode: 'edited' });
  await nextTick();
  assert.ok(panel.button('运行自测').props.disabled);
  finishOld(response({ runId: '1', status: 'SUCCEEDED', stdout: 'original' }));
  await setImmediate();
  assert.ok(panel.text().includes('original'));
  assert.ok(panel.text().includes('上次运行后已修改'));
  panel.button('运行自测').props.onClick();
  await setImmediate();
  panel.button('重试查询').props.onClick();
  await setImmediate();
  assert.equal(writes, 2);
  assert.ok(panel.text().includes('超出输出限制'));
  assert.ok(panel.text().includes('partial'));
  assert.ok(!panel.text().includes('上次运行后已修改'));
});

test('navigating to another problem discards a late creation response without polling the old run', async context => {
  let acknowledge;
  const reads = [];
  context.mock.method(globalThis, 'fetch', async (path, options) => {
    if (path.endsWith('/csrf')) return response({ headerName: 'X-CSRF-TOKEN', token: 'test' });
    if (options.method === 'POST') return new Promise(resolve => { acknowledge = resolve; });
    reads.push(path);
    return response({ runId: 'old', status: 'SUCCEEDED', stdout: 'stale' });
  });
  const panel = mount(context);
  panel.button('运行自测').props.onClick();
  await setImmediate();
  panel.update({ problemKey: 'P2' });
  acknowledge(response({ runId: 'old' }));
  await setImmediate();
  assert.deepEqual(reads, []);
  assert.ok(!panel.text().includes('stale'));
  assert.equal(panel.button('运行自测').props.disabled, false);
  panel.update({ disabled: true });
  assert.equal(panel.button('运行自测'), undefined);
});

for (const code of [401, 403, 404]) {
  test(`a definitive ${code} while reading a run lets the student start a fresh run`, async context => {
    const inputs = [];
    context.mock.method(globalThis, 'fetch', async (path, options) => {
      if (path.endsWith('/csrf')) return response({ headerName: 'X-CSRF-TOKEN', token: 'test' });
      if (options.method === 'POST') {
        inputs.push(JSON.parse(options.body));
        return response({ runId: String(inputs.length) });
      }
      if (path.endsWith('/1')) return Response.json({ code, message: '任务不可用', data: null }, { status: code });
      return response({ runId: '2', status: 'SUCCEEDED', stdout: 'new output' });
    });
    const panel = mount(context);
    panel.button('运行自测').props.onClick();
    await setImmediate();
    assert.ok(panel.text().includes('任务不可用'));
    panel.update({ sourceCode: 'new source' });
    await nextTick();
    panel.button('运行自测').props.onClick();
    await setImmediate();
    assert.equal(inputs[1].sourceCode, 'new source');
    assert.ok(panel.text().includes('new output'));
  });
}

test('an expired session during creation displays the rejection and permits an explicit retry', async context => {
  let creates = 0;
  context.mock.method(globalThis, 'fetch', async (path, options) => {
    if (path.endsWith('/csrf')) return response({ headerName: 'X-CSRF-TOKEN', token: 'test' });
    if (options.method === 'POST' && ++creates === 1) {
      return Response.json({ code: 401, message: '请重新登录', data: null }, { status: 401 });
    }
    if (options.method === 'POST') return response({ runId: 'r1' });
    return response({ runId: 'r1', status: 'SUCCEEDED', stdout: 'after login' });
  });
  const panel = mount(context);
  panel.button('运行自测').props.onClick();
  await setImmediate();
  assert.ok(panel.text().includes('请重新登录'));
  assert.equal(creates, 1);
  panel.button('运行自测').props.onClick();
  await setImmediate();
  assert.ok(panel.text().includes('after login'));
});

test('loading a practice example waits for explicit execution and delivers the actual output', async context => {
  let result;
  let creates = 0;
  context.mock.method(globalThis, 'fetch', async (path, options) => {
    if (path.endsWith('/csrf')) return response({ headerName: 'X-CSRF-TOKEN', token: 'test' });
    if (options.method === 'POST') {
      creates++;
      return response({ runId: 'practice' });
    }
    return response({ runId: 'practice', status:'SUCCEEDED', stdout:'2' });
  });
  const panel = mount(context);
  panel.update({practiceSample: {inputData:'2\n1 1', outputData:'1'}, onCompared: value => { result = value; }});
  await nextTick();
  assert.equal(panel.elements('textarea')[0].props.value, '2\n1 1');
  assert.equal(creates, 0);
  panel.button('运行自测').props.onClick();
  await setImmediate();
  assert.equal(creates, 1);
  assert.deepEqual(result, {stdin:'2\n1 1', stdout:'2'});
});
