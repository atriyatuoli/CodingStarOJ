const assert = require('node:assert/strict');
const { chromium } = require('playwright');

const checkTeacherDiagnostic = async () => {
  const browser = await chromium.launch({ executablePath: process.env.REPLAY_BROWSER_PATH || undefined });
  try {
    const page = await browser.newPage();
    const id = 'apg_fixture';
    const task = { generationId: id, topicHint: '教师故障回放', status: 'UNCERTAIN',
      stage: 'UNCERTAIN', errorMessage: 'AI:test_plan:DUPLICATE_INPUT' };
    await page.addInitScript(id => sessionStorage.setItem('codingstaroj.ai-problem-generation.current',
      JSON.stringify({ id })), id);
    await page.route(url => url.pathname.startsWith('/api/'), route => {
      assert.equal(route.request().method(), 'GET');
      const path = new URL(route.request().url()).pathname;
      const data = path.endsWith('/' + id) ? task : path.endsWith('/me')
        ? { id: 1, username: 'fixture', nickname: '测试教师', role: 'TEACHER' } : {};
      return route.fulfill({ json: { code: 200, message: 'ok', data } });
    });
    await page.goto('http://127.0.0.1:5173/admin/problem-generations/new');
    for (const rule of ['DUPLICATE_INPUT', 'PROVIDER_5XX']) {
      task.errorMessage = 'AI:test_plan:' + rule;
      await page.reload();
      const alert = page.locator('.alert-error').filter({ hasText: '生成测试数据' });
      await alert.waitFor();
      const message = await alert.innerText();
      assert.ok(message.includes(rule === 'DUPLICATE_INPUT' ? '测试输入与样例或其他测试重复' : '模型服务返回了服务器错误'));
      assert.ok(message.includes(id));
      assert.equal(await page.getByRole('button', { name: '确认发布题目' }).count(), 0);
    }
  } finally {
    await browser.close();
  }
};

checkTeacherDiagnostic().catch(error => { console.error(error); process.exitCode = 1; });
