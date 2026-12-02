const assert = require('node:assert/strict');
const { chromium } = require('playwright');

const replay = async () => {
  const browser = await chromium.launch({ executablePath: process.env.BROWSER_EXECUTABLE });
  try {
    const page = await browser.newPage();
    page.setDefaultTimeout(5000);
    const queries = [];
    const tags = [
      { code: 'dp', category: 'ALGORITHM', displayName: '动态规划' },
      { code: 'tree', category: 'DATA_STRUCTURE', displayName: '树' }
    ];
    await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
      const url = new URL(route.request().url());
      let data;
      if (url.pathname === '/api/problems') {
        queries.push(url.searchParams);
        data = [{ id: 'P10001', title: '练习题', difficulty: 'EASY', tags, personalStateAvailable: true, solved: false, favorite: false }];
      } else if (url.pathname === '/api/problem-tags') {
        data = tags;
      } else if (url.pathname === '/api/auth/me') {
        data = { id: 1, username: 'student', nickname: '学生', role: 'STUDENT' };
      } else if (url.pathname === '/api/auth/csrf') {
        data = { headerName: 'X-CSRF-TOKEN', token: 'test-token' };
      } else if (url.pathname === '/api/problems/P10001/favorite') {
        data = { favorite: route.request().method() === 'PUT', personalStateAvailable: true, solved: false };
      }
      await route.fulfill({ json: { code: 200, data: data ?? {}, message: 'ok' } });
    });
    await page.goto(new URL('/', process.env.BASE_URL ?? 'http://localhost:5173').href);
    await page.getByRole('link', { name: '练习题' }).waitFor();
    const chooseTags = page.getByRole('button', { name: '选择知识点' });
    await chooseTags.click();
    const dialog = page.getByRole('dialog');
    await dialog.getByLabel('动态规划').check();
    await dialog.getByRole('searchbox').fill('树');
    await dialog.getByLabel('树', { exact: true }).check();
    await dialog.getByRole('button', { name: '确认' }).click();
    await page.getByRole('button', { name: '移除动态规划' }).waitFor();
    await chooseTags.click();
    await dialog.getByLabel('树', { exact: true }).uncheck();
    await page.keyboard.press('Escape');
    assert.equal(await page.getByRole('button', { name: '移除树' }).count(), 1);
    await page.getByRole('button', { name: '移除动态规划' }).click();
    await page.getByLabel('难度', { exact: true }).selectOption('EASY');
    await page.getByLabel('只看收藏').check();
    await page.getByRole('searchbox').fill('P10001');
    assert.equal(queries.length, 1);
    await Promise.all([
      page.waitForResponse((response) => new URL(response.url()).pathname === '/api/problems'),
      page.getByRole('searchbox').press('Enter')
    ]);
    assert.deepEqual(Object.fromEntries(queries[1]), { keyword: 'P10001', difficulty: 'EASY', tag: 'tree', favoriteOnly: 'true' });
    await page.getByRole('button', { name: '移除关键词' }).click();
    await page.getByRole('button', { name: '移除难度' }).click();
    await page.getByRole('button', { name: '移除只看收藏' }).click();
    await page.getByLabel('只看已解决').check();
    await page.getByRole('button', { name: '移除只看已解决' }).click();
    await page.getByRole('button', { name: '清空条件' }).click();
    assert.equal(await page.getByRole('searchbox').inputValue(), '');
    assert.equal(queries.length, 2);
    await Promise.all([
      page.waitForResponse((response) => new URL(response.url()).pathname === '/api/problems'),
      page.getByRole('button', { name: '搜索', exact: true }).click()
    ]);
    assert.equal(queries[2].size, 0);
    await page.getByRole('button', { name: '收藏题目' }).click();
    await page.getByRole('button', { name: '取消收藏' }).click();
    await page.getByRole('button', { name: '收藏题目' }).waitFor();
    assert.equal(queries.length, 3);
    await page.setViewportSize({ width: 375, height: 720 });
    await chooseTags.click();
    await dialog.getByLabel('动态规划').check();
    await dialog.getByRole('button', { name: '取消' }).click();
    assert.equal(await page.getByRole('button', { name: '移除动态规划' }).count(), 0);
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth), true);
  } finally {
    await browser.close();
  }
};

replay().catch((error) => { console.error(error); process.exitCode = 1; });
