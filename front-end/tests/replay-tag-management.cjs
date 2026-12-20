const assert = require('node:assert/strict');
const { chromium } = require('playwright');

async function replay() {
  const browser = await chromium.launch({ executablePath: process.env.BROWSER_EXECUTABLE });
  try {
    const page = await browser.newPage({ viewport: { width: 1200, height: 750 } });
    page.setDefaultTimeout(8000);
    const base = process.env.BASE_URL ?? 'http://localhost:5173';
    let role = 'TEACHER';
    let status = 503;
    const categories = [];
    const tags = [
      { code: 'ALGORITHM_DP', displayName: '动态规划', category: 'ALGORITHM', active: true, problemCount: 8 },
      { code: 'DATA_STRUCTURE_ARRAY', displayName: '数组', category: 'DATA_STRUCTURE', active: true, problemCount: 0 },
      { code: 'TECHNIQUE_PREFIX_SUM', displayName: '前缀和', category: 'TECHNIQUE', active: false, problemCount: 0 }
    ];
    await page.route(url => url.pathname.startsWith('/api/'), route => {
      const req = route.request();
      const url = new URL(req.url());
      const ok = data => route.fulfill({ json: { code: 200, data, message: 'ok' } });
      if (url.pathname === '/api/auth/me') return ok({ userId: 7, role, nickname: '教师', username: 'test' });
      if (url.pathname === '/api/auth/csrf') return ok({ headerName: 'X-CSRF-TOKEN', token: 'fixture' });
      if (url.pathname === '/api/problem-tags') return ok(tags.filter(tag => tag.active));
      if (!url.pathname.startsWith('/api/problem-tags/manage')) return ok([]);
      if (status !== 200) return route.fulfill({status, json: { code: status, data: null, message: '加载失败' }});
      const categoryRequest = url.pathname.endsWith('/categories');
      if (req.method() === 'GET') {
        if (categoryRequest) return ok(categories);
        const params = url.searchParams;
        const page = Number(params.get('page'));
        const pageSize = Number(params.get('pageSize'));
        const keyword = params.get('keyword') || '';
        const categoryCounts = Object.fromEntries(categories.map(name => [name, 0]));
        const matches = tags.filter(tag =>
          (!params.has('active') || String(tag.active) === params.get('active')) &&
          [tag.code, tag.displayName].some(value => value.toLowerCase().includes(keyword.toLowerCase())));
        for (const tag of matches) categoryCounts[tag.category] = (categoryCounts[tag.category] || 0) + 1;
        const filtered = matches.filter(tag => !params.has('category') || tag.category === params.get('category'));
        return ok({items: filtered.slice((page - 1) * pageSize, page * pageSize),
          page, pageSize, total: filtered.length, categoryCounts});
      }
      assert.equal(req.headers()['x-csrf-token'], 'fixture');
      if (categoryRequest) categories.push(req.postDataJSON().displayName);
      else if (req.method() === 'POST') {
        const tag = req.postDataJSON();
        tag.code ||= 'TAG_0123456789';
        tags.push({ ...tag, active: true, problemCount: 0 });
        return ok(tag.code);
      }
      else if (url.pathname.endsWith('/active')) tags.at(-1).active = url.searchParams.get('active') === 'true';
      else Object.assign(tags.at(-1), req.postDataJSON());
      return ok(null);
    });
    const click = name => page.getByRole('button', { name, exact: true }).click();
    await page.goto(base + '/admin/problems');
    await page.getByText('知识点管理').click();
    await page.getByText('重新加载').waitFor();
    status = 200;
    await click('重新加载');
    await page.getByText('动态规划').waitFor();
    assert(await page.locator('tr').filter({hasText:'动态规划'}).getByText('停用').isDisabled());
    await page.getByRole('button', {name:/^算法/}).click();
    await page.getByText('共 1 项').waitFor();
    assert.equal(await page.locator('tbody tr').count(), 1);
    await page.getByLabel('状态', {exact:true}).selectOption('inactive');
    await click('清除筛选');
    await page.getByText('共 3 项').waitFor();
    assert.equal(await page.locator('tbody tr').count(), 3);
    await page.setViewportSize({width:375,height:750});
    assert(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
    await page.setViewportSize({width:1200,height:750});
    for (let i = 1; i <= 43; i++) tags.push({
      code: 'TEST_' + i, displayName: '分页测试' + i, category: 'SYNTAX', active: true, problemCount: 0
    });
    await page.reload();
    await page.getByText('共 46 项', {exact:true}).waitFor();
    if (process.env.SNAPSHOT) await page.screenshot({ path: process.env.SNAPSHOT });
    assert.equal(await page.locator('tbody tr').count(), 20);
    await click('下一页');
    await page.getByText('TEST_18', {exact:true}).waitFor();
    await click('返回上一页');
    await page.getByText('动态规划').waitFor();
    await page.getByLabel('页码').fill('3');
    await click('跳转');
    await page.getByText('TEST_43', {exact:true}).waitFor();
    assert.equal(await page.locator('tbody tr').count(), 6);
    await page.getByLabel('每页条数').selectOption('10');
    await page.getByText('动态规划').waitFor();
    assert.equal(await page.locator('tbody tr').count(), 10);
    await page.getByLabel('搜索知识点').fill('test_43');
    await page.getByText('共 1 项').waitFor();
    await page.getByText('TEST_43', {exact:true}).waitFor();
    await click('重置');
    await page.getByText('共 46 项', {exact:true}).waitFor();
    await click('新增知识点');
    await page.getByLabel('名称', {exact:true}).fill('自动编号示例');
    assert.equal(await page.getByPlaceholder('留空自动生成').inputValue(), '');
    await click('保存');
    await page.getByText('已新增“自动编号示例”，编号为 TAG_0123456789').waitFor();
    await page.getByText('TAG_0123456789', {exact:true}).waitFor();
    await page.getByRole('row').filter({hasText:'自动编号示例'}).getByText('编辑').click();
    assert(await page.locator('dialog input[readonly]').isVisible());
    await click('取消');
    await click('新增大类');
    await page.getByLabel('大类名称').fill('数学');
    await click('保存');
    await page.getByText('添加第一个知识点').waitFor();
    await page.reload();
    await page.getByRole('button', {name:/^数学/}).click();
    await click('添加第一个知识点');
    assert.equal(await page.locator('dialog select').inputValue(), '数学');
    await page.getByLabel('名称', {exact:true}).fill('排序');
    await page.locator('dialog input').last().fill('sort');
    await click('保存');
    await page.getByText('SORT', {exact:true}).waitFor();
    assert.equal(tags.at(-1).category, '数学');
    await page.getByLabel('搜索知识点').fill('sort');
    await click('编辑');
    await page.getByLabel('名称', {exact:true}).fill('排序算法');
    await click('保存');
    await page.getByRole('row').filter({hasText:'排序算法'}).waitFor();
    await click('停用');
    await click('确认停用');
    await click('启用');
    await click('确认启用');
    await page.getByRole('row').filter({hasText:'已启用'}).waitFor();
    await page.setViewportSize({width:375,height:750});
    assert(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
    status = 401;
    await click('编辑');
    await click('保存');
    await page.waitForURL('**/login?**');
    role = 'STUDENT';
    await page.goto(base + '/admin/problem-tags');
    await page.waitForURL(base + '/');
    await click('选择知识点');
    await page.getByRole('group', {name:'数学'}).getByText('排序算法').waitFor();
  } finally {
    await browser.close();
  }
}
replay().catch(error => { console.error(error); process.exitCode = 1; });
