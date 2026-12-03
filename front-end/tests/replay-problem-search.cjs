/**
 * Start the frontend and run node tests/replay-problem-search.cjs from front-end.
 * Playwright must be available locally or via NODE_PATH. BASE_URL defaults to
 * http://localhost:5173. Set BROWSER_EXECUTABLE to use an installed Chromium browser.
 */
const assert = require('node:assert/strict');
const { chromium } = require('playwright');

const replay = async () => {
  const browser = await chromium.launch({ executablePath: process.env.BROWSER_EXECUTABLE });
  try {
    const page = await browser.newPage();
    page.setDefaultTimeout(5000);
    const queries = [];
    let favorite = true;
    let failFavorite = true;
    let failSearch = true;
    let role = 'STUDENT';
    const tags = [
      { code: 'dp', category: 'ALGORITHM', displayName: '动态规划' },
      { code: 'tree', category: 'DATA_STRUCTURE', displayName: '树' }
    ];
    await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
      const url = new URL(route.request().url());
      let data;
      if (url.pathname === '/api/problems') {
        queries.push(url.searchParams);
        if (url.searchParams.get('keyword') === 'empty') {
          if (failSearch) {
            failSearch = false;
            return route.fulfill({ json: { code: 500, data: null, message: '搜索失败' } });
          }
          data = [];
        } else {
          data = url.searchParams.has('favoriteOnly') && !favorite ? [] :
            [{ id: 'P10001', title: '练习题', difficulty: 'EASY', tags, personalStateAvailable: true, solved: false, favorite }];
        }
      } else if (url.pathname === '/api/problem-tags') {
        data = tags;
      } else if (url.pathname === '/api/auth/me') {
        if (!role) return route.fulfill({ status: 401, json: { code: 401, data: null, message: '登录已过期' } });
        data = { id: 1, username: 'user', nickname: '用户', role };
      } else if (url.pathname === '/api/auth/csrf') {
        data = { headerName: 'X-CSRF-TOKEN', token: 'test-token' };
      } else if (url.pathname === '/api/problems/P10001/favorite') {
        if (failFavorite) {
          failFavorite = false;
          return route.fulfill({ json: { code: 500, data: null, message: '收藏更新失败' } });
        }
        favorite = route.request().method() === 'PUT';
        data = { favorite, personalStateAvailable: true, solved: false };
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
    await page.getByRole('button', { name: '取消收藏' }).click();
    await page.getByText('收藏更新失败').waitFor();
    await page.getByText('共 1 道').waitFor();
    await page.getByRole('button', { name: '取消收藏' }).click();
    await page.getByText('没有找到匹配题目').waitFor();
    await page.getByText('共 0 道').waitFor();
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
    await page.goBack();
    await page.getByRole('button', { name: '移除只看收藏' }).waitFor();
    await page.getByText('没有找到匹配题目').waitFor();
    assert.equal(await page.getByRole('searchbox').inputValue(), 'P10001');
    await page.goForward();
    await page.getByRole('link', { name: '练习题' }).waitFor();
    await page.getByRole('searchbox').fill('empty');
    await page.getByRole('searchbox').press('Enter');
    await page.getByRole('alert').filter({ hasText: '搜索失败' }).waitFor();
    assert.equal(await page.getByRole('table').count(), 0);
    assert.equal(await page.getByText(/共 \d+ 道/).count(), 0);
    await page.getByRole('searchbox').fill('未提交');
    await page.getByRole('button', { name: '重试搜索' }).click();
    await page.getByText('没有找到匹配题目').waitFor();
    assert.equal(queries.at(-1).get('keyword'), 'empty');
    assert.equal(await page.getByRole('searchbox').inputValue(), '未提交');
    role = 'TEACHER';
    await page.goto(new URL('/', page.url()).href);
    await page.getByRole('link', { name: '练习题' }).waitFor();
    role = null;
    await page.reload();
    await page.waitForURL(url => url.pathname === '/login');
  } finally {
    await browser.close();
  }
};

replay().catch((error) => { console.error(error); process.exitCode = 1; });
