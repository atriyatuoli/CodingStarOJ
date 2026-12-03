/** Run against a local frontend using BASE_URL, NODE_PATH and optional BROWSER_EXECUTABLE. */
const assert = require('node:assert/strict');
const { chromium } = require('playwright');

const replay = async () => {
  const browser = await chromium.launch({ executablePath: process.env.BROWSER_EXECUTABLE });
  try {
    const page = await browser.newPage();
    const errors = [];
    page.on('pageerror', error => errors.push(error.message));
    page.setDefaultTimeout(5000);
    const tag = { code: 'SORT', displayName: '排序', category: 'ALGORITHM' };
    const existing = {
      id: 'P10001', title: '排序练习', statementFormat: 'PLAIN', statementContent: '',
      description: '将数字排序', inputDescription: '三个整数', outputDescription: '升序排列',
      sampleInput: '3 1 2', sampleOutput: '1 2 3', constraints: '', timeLimitMs: 1000,
      memoryLimitMb: 256, supportedLanguages: ['CPP17'], difficulty: 'MEDIUM', tags: [tag],
      publicationStatus: 'DRAFT'
    };
    const statements = [];
    const metadata = [];
    let catalogAvailable = false;
    let catalogRequests = 0;
    let searches = 0;
    let role = 'TEACHER';
    const base = process.env.BASE_URL ?? 'http://localhost:5173';
    await page.route(url => url.pathname.startsWith('/api/'), async route => {
      const request = route.request();
      const { pathname } = new URL(request.url());
      const success = data => route.fulfill({ json: { code: 200, data, message: 'ok' } });
      if (pathname === '/api/auth/me') return success({ userId: 7, username: 'user', nickname: '用户', role });
      if (pathname === '/api/auth/csrf') return success({ headerName: 'X-CSRF-TOKEN', token: 'tag-test' });
      if (pathname === '/api/admin/problem-generations/health') return success({ status: 'UP', message: '服务已就绪' });
      if (pathname === '/api/problem-tags') {
        catalogRequests++;
        return catalogAvailable ? success([tag]) : route.fulfill({ status: 503, json: { code: 503, data: null, message: '目录暂不可用' } });
      }
      if (pathname.endsWith('/metadata')) {
        const body = request.postDataJSON();
        metadata.push(body);
        return success({ difficulty: body.difficulty, tags: body.tagCodes.length ? [tag] : [] });
      }
      if (pathname === '/api/admin/problems/P10001' || pathname === '/api/admin/problems') {
        if (request.method() === 'GET') return success(existing);
        statements.push(request.postDataJSON());
        return success({ ...existing, ...statements.at(-1), id: request.method() === 'POST' ? 'P10002' : existing.id });
      }
      if (pathname === '/api/admin/problems/P10002') return success({ ...existing, ...statements.at(-1), id: 'P10002', tags: [] });
      if (pathname === '/api/problems') {
        searches++;
        return success([]);
      }
      return success({});
    });
    await page.goto(new URL('/admin/problems/P10001/edit', base).href);
    const title = page.getByLabel('题目标题');
    await title.fill('修改后的排序练习');
    await page.getByLabel('题目难度').selectOption('HARD');
    const save = page.getByRole('button', { name: '保存题面' });
    await save.click();
    await page.getByText(/题面已保存/).waitFor();
    assert.equal(statements[0].title, '修改后的排序练习');
    assert.deepEqual(metadata[0], { difficulty: 'HARD', tagCodes: ['SORT'] });

    await title.fill('尚未提交的修改');
    catalogAvailable = true;
    await page.getByRole('button', { name: /重试知识点/ }).click();
    const selected = page.getByRole('checkbox', { name: '排序' });
    await selected.waitFor();
    assert.equal(await selected.isChecked(), true);
    assert.equal(await title.inputValue(), '尚未提交的修改');
    page.on('dialog', dialog => dialog.accept());
    await page.getByRole('link', { name: '题库', exact: true }).first().click();
    await page.getByRole('button', { name: '选择知识点' }).click();
    await page.getByRole('dialog').getByRole('checkbox', { name: '排序' }).waitFor();
    assert.equal(catalogRequests, 2);

    catalogAvailable = false;
    await page.goto(new URL('/admin/problems/new', base).href);
    await title.fill('新建练习');
    await page.getByPlaceholder('说明题目需要解决的问题。').fill('输出数字一');
    await page.getByPlaceholder('说明输入格式。').fill('无输入');
    await page.getByPlaceholder('说明输出格式。').fill('一个整数');
    await page.getByPlaceholder('标程必须输出与这里等价的结果').fill('1');
    await save.click();
    await page.waitForURL('**/admin/problems/P10002/edit');
    assert.equal(statements[1].title, '新建练习');
    assert.deepEqual(metadata[1], { difficulty: 'UNSET', tagCodes: [] });

    role = 'STUDENT';
    await page.goto(new URL('/', base).href);
    await page.getByText('没有找到匹配题目').waitFor();
    const initialSearches = searches;
    const keyword = page.getByRole('searchbox', { name: '关键词' });
    const difficulty = page.getByRole('combobox', { name: '难度', exact: true });
    await keyword.fill('待搜索');
    await difficulty.selectOption('HARD');
    await page.getByRole('button', { name: '选择知识点' }).click();
    const dialog = page.getByRole('dialog');
    await dialog.getByText('目录暂不可用').waitFor();
    catalogAvailable = true;
    await dialog.getByRole('button', { name: '重试' }).click();
    await dialog.getByRole('checkbox', { name: '排序' }).waitFor();
    await dialog.getByRole('button', { name: '取消' }).click();
    assert.equal(await keyword.inputValue(), '待搜索');
    assert.equal(await difficulty.inputValue(), 'HARD');
    assert.equal(searches, initialSearches);
    assert.equal(new URL(page.url()).search, '');
    assert.deepEqual(errors, []);
  } finally {
    await browser.close();
  }
};

replay().catch(error => { console.error(error); process.exitCode = 1; });
