import assert from 'node:assert/strict';
import { setImmediate } from 'node:timers/promises';
import test from 'node:test';
import { contents, loadPanel, node, renderer } from './panelRenderer.mjs';

const page = await loadPanel('../pages/coach/EvaluationPage.vue');
for (const status of [200, 403, 401]) {
  test('open evaluation HTTP ' + status, async t => {
    let saved;
    t.mock.method(globalThis, 'fetch', async (url, options) => {
      if (options.method === 'POST') saved = JSON.parse(options.body);
      const data = url.endsWith('/csrf') ? { headerName: 'X-CSRF-TOKEN', token: 'test' }
        : [{ id:'window-1', left:'甲', right:'乙', context:'模拟', ...saved }];
      return new Response(JSON.stringify({code:status, message:'拒绝', data:status === 200 ? data : null}), {status});
    });
    const root = node('root');
    const app = renderer.createApp(page);
    app.mount(root);
    t.after(() => app.unmount());
    await setImmediate();
    const button = contents(root).find(item => item.type === 'button' && item.text === '平局');
    if (status !== 200) return assert.equal(button, undefined);
    button.props.onClick();
    await setImmediate();
    assert.equal(saved.choice, 'TIE');
  });
}
