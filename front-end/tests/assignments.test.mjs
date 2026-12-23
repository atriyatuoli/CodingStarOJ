import assert from 'node:assert/strict';
import { setImmediate } from 'node:timers/promises';
import test from 'node:test';
import { h } from 'vue';
import { contents, loadPanel, node, renderer } from './panelRenderer.mjs';

const teacher = await loadPanel('../pages/assignment/AssignmentManagementPage.vue');
const student = await loadPanel('../pages/assignment/MyAssignmentsPage.vue');
const result = (data, code = 200, message = 'ok') => new Response(JSON.stringify({ code, message, data }), { status: code });
const problem = { domainId: 21, id: 'P00305', title: '区间和', referenceReady: true,
  archived: false, hiddenByContest: false, publicationStatus: 'PUBLISHED' };
const assignment = { id: 7, title: '周练', startsAt: '2025-03-01T00:00:00Z', endsAt: '2099-03-02T00:00:00Z' };

async function show(t, page, respond) {
  globalThis.Document = class Document {};
  globalThis.ShadowRoot = class ShadowRoot {};
  const root = node('root');
  const app = renderer.createApp(page);
  app.component('RouterLink', { render() { return h('a', { href: this.$attrs.to }, this.$slots.default()); } });
  t.after(() => { app.unmount(); delete globalThis.Document; delete globalThis.ShadowRoot; });
  t.mock.method(globalThis, 'fetch', async (path, options) => path.endsWith('/csrf')
    ? result({ headerName: 'X-CSRF-TOKEN', token: 'demo' }) : respond(path, options));
  app.mount(root);
  await setImmediate();
  const find = (type, text) => contents(root).find(el => el.type === type && (!text || el.text === text));
  return {
    find,
    text: () => contents(root).map(el => el.text).join(' '),
    links: () => contents(root).filter(el => el.type === 'a').map(el => el.props.href),
    click: async label => { find('button', label).props.onClick(); await setImmediate(); },
    fill: async (name, value) => {
      const field = contents(root).find(el => el.props.name === name);
      field.value = value;
      field.props.input({ target: field });
      await setImmediate();
    },
    submit: async () => { find('form').props.onSubmit({ preventDefault() {} }); await setImmediate(); }
  };
}

test('one assignment publishes the roster, available problem ids and time window in one request', async t => {
  const writes = [];
  const ui = await show(t, teacher, (path, options) => {
    if (path === '/api/admin/problems') return result([problem,
      { ...problem, domainId: 22, archived: true, title: '归档题' },
      { ...problem, domainId: 23, hiddenByContest: true, title: '竞赛题' },
      { ...problem, domainId: 24, publicationStatus: 'DRAFT', title: '草稿题' }]);
    if (!options.body) return result([]);
    writes.push({ path, method: options.method, body: JSON.parse(options.body) });
    return result({ id: 5, ...JSON.parse(options.body) });
  });
  await ui.click('布置作业');
  assert.match(ui.text(), /区间和/);
  assert.doesNotMatch(ui.text(), /归档题|竞赛题|草稿题/);
  await ui.fill('title', '周末练习');
  await ui.fill('usernames', 'alice，bob\nalice');
  await ui.fill('startsAt', '2099-10-01T10:00');
  await ui.fill('endsAt', '2099-10-01T09:00');
  const box = contents(ui.find('form')).find(el => el.props.type === 'checkbox');
  box.checked = true;
  box.props.onChange({ target: box });
  await ui.submit();
  assert.equal(writes.length, 0);
  await ui.fill('endsAt', '2099-10-01T11:00');
  await ui.submit();
  assert.deepEqual(writes, [{ path: '/api/admin/coach/assignments', method: 'POST', body: {
    title: '周末练习', usernames: ['alice', 'bob'], problemIds: [21],
    startsAt: new Date('2099-10-01T10:00').toISOString(), endsAt: new Date('2099-10-01T11:00').toISOString()
  } }]);
});

test('editing retains unavailable problems until the teacher explicitly removes them', async t => {
  const writes = [];
  const ui = await show(t, teacher, (path, options) => {
    if (path === '/api/admin/problems') return result([problem]);
    const original = { ...assignment, usernames: ['alice'], problemIds: [21, 89] };
    if (!options.body) return result([original]);
    writes.push({ path, method: options.method, ids: JSON.parse(options.body).problemIds });
    return result(original);
  });
  await ui.click('编辑');
  assert.match(ui.text(), /不可用/);
  await ui.submit();
  assert.equal(writes.length, 0);
  await ui.click('移除');
  await ui.submit();
  assert.deepEqual(writes, [{ path: '/api/admin/coach/assignments/7', method: 'PUT', ids: [21] }]);
});

test('an unavailable roster can be reloaded, and withdrawal requires a second click', async t => {
  let offline = true;
  const deletes = [];
  const ui = await show(t, teacher, (path, options) => {
    if (path === '/api/admin/problems') return result([problem]);
    if (offline) return result(null, 503, '作业服务暂不可用');
    if (options.method === 'DELETE') {
      deletes.push(path);
      return result(null);
    }
    return result([{ ...assignment, usernames: ['alice'], problemIds: [21] }]);
  });
  assert.match(ui.text(), /作业服务暂不可用/);
  assert.doesNotMatch(ui.text(), /暂无作业/);
  offline = false;
  await ui.click('重新加载');
  await ui.click('撤回');
  await ui.click('取消');
  assert.deepEqual(deletes, []);
  await ui.click('撤回');
  await ui.click('确认撤回');
  assert.deepEqual(deletes, ['/api/admin/coach/assignments/7']);
  assert.doesNotMatch(ui.text(), /周练/);
});

test('students get problem links, independent work instructions and no coach shortcut', async t => {
  const ui = await show(t, student, path => {
    assert.equal(path, '/api/coach/assignments');
    return result([{ ...assignment, problems: [{ problemKey: 'P00305', title: '区间和' }] },
      { ...assignment, id: 8, endsAt: '2025-04-01T12:00:00Z', problems: [] }]);
  });
  assert.deepEqual(ui.links(), ['/problems/P00305']);
  assert.match(ui.text(), /独立完成/);
  assert.match(ui.text(), /已截止/);
  assert.match(ui.text(), /暂无可查看/);
});

test('an expired student session clears the previously loaded assignment list', async t => {
  let expired = false;
  const ui = await show(t, student, () => expired ? result(null, 401, '登录已过期')
    : result([{ ...assignment, problems: [{ problemKey: 'P00305', title: '区间和' }] }]));
  expired = true;
  await ui.click('刷新');
  assert.match(ui.text(), /登录已过期/);
  assert.doesNotMatch(ui.text(), /周练|区间和/);
});
