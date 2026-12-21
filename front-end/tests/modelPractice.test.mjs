import assert from 'node:assert/strict';
import test from 'node:test';
import { createVNode, nextTick } from 'vue';
import { contents, loadPanel, node, renderer } from './panelRenderer.mjs';

const Panel = await loadPanel('problem/ModelPractice.vue');
const mount = (t, overrides = {}) => {
  const root = node('root');
  const props = { practice: 'distance', problemKey: 'P1', userId: 12, ...overrides };
  const update = values => renderer.render(createVNode(Panel, { ...Object.assign(props, values) }), root);
  update({});
  const close = () => renderer.render(null, root);
  t.after(close);
  const find = (type, label) => contents(root).find(item => item.type === type && item.text.includes(label));
  return {
    update, close, text: () => contents(root).map(el => el.text).join(' '),
    async write(value) { find('textarea', '').props.onInput({ target: { value } }); await nextTick(); },
    async click(label) {
      const el = find('button', label);
      assert.ok(el && !el.props.disabled, label);
      el.props.onClick();
      await nextTick();
    },
  };
};

test('confusing equal values with minima leads to a counterexample before coding', async t => {
  const page = mount(t);
  await page.click('任意相等');
  assert.match(page.text(), /\[1,2,2,1\].*两个 2.*合法/);
  await page.click('不合法');
  await page.click('直接编码');
  assert.match(page.text(), /循环范围/);
});

test('corrections, conjectures and hints persist for this user and problem only', async t => {
  const data = new Map();
  Object.defineProperty(globalThis, 'localStorage', { configurable: true,
    value: { getItem: key => data.get(key), setItem: (key, value) => data.set(key, value) } });
  t.after(() => delete globalThis.localStorage);
  const page = mount(t);
  await page.click('观察');
  await page.write('3, 4, 2');
  await page.write('3, 5, 2');
  await page.click('猜想');
  await page.write('只比较相邻位置');
  await page.click('提示');
  await page.click('暂停');
  page.close();
  const restored = mount(t);
  await restored.click('继续');
  assert.match(restored.text(), /3, 5, 2/);
  assert.match(restored.text(), /只比较相邻位置/);
  assert.match(restored.text(), /已看提示/);
  assert.doesNotMatch(mount(t, {userId:13}).text(), /只比较相邻位置/);
  assert.doesNotMatch(mount(t, {problemKey:'P2'}).text(), /只比较相邻位置/);
});


test('a failed comparison records the exact difference and a pass invites observation', async t => {
  let sample;
  const page = mount(t, {onLoad: value => { sample = value; }});
  await page.click('直接编码');
  await page.click('载入自测');
  assert.equal(sample.inputData, '6\n1 2 1 1 2 1');
  page.update({result: {stdin: sample.inputData, stdout: '2'}});
  await nextTick();
  assert.match(page.text(), /暴力结果 1.*实际输出 2/);
  page.update({result: {stdin: sample.inputData, stdout: '1\n'}});
  await nextTick();
  assert.match(page.text(), /仅此例一致/);
  assert.match(page.text(), /0、3、5/);
  await page.click('换例子');
  await page.click('载入自测');
  assert.equal(sample.inputData, '2\n1 1');
  assert.match(page.text(), /实际输出 2/);
});


test('queue simulation can finish without optimization', async t => {
  let sample;
  const page = mount(t, {practice: 'queue', onLoad: value => { sample = value; }});
  assert.match(page.text(), /队首/);
  await page.click('直接编码');
  await page.click('载入自测');
  assert.equal(sample.inputData, '4\n8 3 0 6');
  page.update({result: {stdin: sample.inputData, stdout: '3'}});
  await nextTick();
  assert.doesNotMatch(page.text(), /练习结束/);
  await page.click('结束模拟');
  assert.match(page.text(), /练习结束/);
  assert.doesNotMatch(page.text(), /优化/);
});

test('the student checks all three distances before suggesting any shortcut', async t => {
  const page = mount(t);
  await page.click('观察');
  await page.write('3，4，2');
  await page.click('核对距离');
  assert.match(page.text(), /再算一下 0 到 5/);
  await page.write('3 5 2');
  await page.click('核对距离');
  assert.match(page.text(), /哪些比较可以省/);
  assert.doesNotMatch(page.text(), /相邻/);
});
