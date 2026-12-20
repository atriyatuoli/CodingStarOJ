const assert = require('node:assert/strict');
const { chromium } = require(process.env.REPLAY_PLAYWRIGHT_PATH || 'playwright');

async function replay() {
  const browser = await chromium.launch({ executablePath: process.env.REPLAY_BROWSER_PATH || undefined });
  try {
    const page = await browser.newPage();
    page.setDefaultTimeout(6500);
    const calls = [];
    const task = {
      generationId: 'apg_review', version: 'initial', topicHint: '求和', status: 'DRAFT_REVIEW',
      stage: 'DRAFT_REVIEW', requestedTestCount: 2, difficulty: 'MEDIUM',
      preview: { casePurposes:[{caseIndex:2,category:'BOUNDARY',rationale:'验证边界'}, {caseIndex:3,category:'RANDOM',rationale:'随机求和'}], title: '数组求和', statement: '## 题目描述\n\n求 **总和** $a_i$。', inputDescription: '一行整数',
        outputDescription: '总和', constraints: '$n>0$', algorithm: '依次累加', proof: '由归纳法可得', complexity: 'O(n)',
        samples: [{ index: 1, inputData: '1 2', outputData: '3' }],
        references: [{ language: 'CPP17', sourceCode: 'int main(){}' }] }
    };
    await page.route(url => url.pathname.startsWith('/api/'), route => {
      const req = route.request();
      const path = new URL(req.url()).pathname;
      calls.push({ path, body: req.postDataJSON() });
      if (path.endsWith('/approve-draft')) {
        Object.assign(task, { status:'VALIDATING', stage:'INPUT_VALIDATION' });
        task.preview.approvedDraft = true;
      }
      if (path.endsWith('/publish')) task.status = 'PUBLISHED';
      const data = path.endsWith('/me') ? { id: 1, username:'fixture', nickname:'测试教师', role:'TEACHER' }
        : path.endsWith('/problem-generations') ? { items:[task], hasMore:false }
        : path.endsWith('/test-cases') ? [{ caseIndex:1, sample:true }, { caseIndex:2, fileBacked:true },
          { caseIndex:3, inputData:'3 4', expectedOutput:'7' }]
        : path.endsWith('/test-cases/2') ? { caseIndex:2, inputData:'a'.repeat(20000), expectedOutput:'42' }
        : task;
      return route.fulfill({ json: { code:200, message:'ok', data } });
    });
    await page.goto('http://127.0.0.1:5173/admin/problem-generations/new');
    const drawer = page.getByRole('dialog');
    await page.getByRole('link', { name:/求和/ }).click();
    await drawer.getByRole('button', { name:'查看并初审' }).waitFor();
    assert.equal(await page.locator('.reader .empty-statement').count(), 1);
    assert.equal(await page.locator('.reader .empty-sample pre').first().textContent(), '');
    assert.equal(await page.locator('.reader .katex').count(), 0);
    await drawer.getByRole('button', { name:'查看并初审' }).click();
    await page.waitForURL(/review\?inspect=1$/);
    await drawer.waitFor({ state:'hidden' });
    await page.locator('.reader .katex').first().waitFor();
    assert.equal(calls.some(c => c.body), false);
    await page.reload();
    await page.locator('.reader .katex').first().waitFor();
    assert.equal(await drawer.count(), 0);
    await page.getByText('解题思路', { exact:true }).click();
    await page.getByText('由归纳法可得').waitFor();
    await page.getByText('STD 标程').click();
    await page.locator('.monaco-editor .view-line').first().waitFor();
    assert.equal(calls.some(c => c.path.includes('test-cases')), false);
    await page.getByRole('button', { name:/初审通过/ }).click();
    for (const status of ['VALIDATING', 'FAILED']) {
      if (status === 'FAILED') {
        task.status = status;
        task.errorMessage = 'AI:review:REVIEW_REJECTED';
        await page.reload();
        await page.getByRole('button', { name:/任务进度 ·/ }).click();
        await page.getByText(/独立审核仍要求修改/).waitFor();
        await page.keyboard.press('Escape');
      }
      await page.getByText(/初审通过版本/).waitFor();
      await page.locator('.reader .katex').first().waitFor();
      await page.locator('.monaco-editor .view-line').first().waitFor();
      assert.equal(await page.getByRole('button', { name:/初审通过|确认发布题目/ }).count(), 0);
      assert.ok(await page.getByRole('button', { name:'测试数据' }).isDisabled());
    }
    assert.equal(calls.some(c => c.path.includes('test-cases')), false);
    task.preview.approvedDraft = false;
    Object.assign(task, { status:'REVIEW_REQUIRED', stage:'REVIEW_PREPARATION',
      version:'final', problemKey:'P001', errorMessage:null });
    await page.reload();
    await page.getByText('发布前终审', { exact:false }).first().waitFor();
    await page.getByRole('button', { name:/任务进度 ·/ }).click();
    await drawer.getByRole('button', { name:'进入教师终审' }).click();
    await drawer.waitFor({ state:'hidden' });
    assert.equal(calls.filter(c => c.body).length, 1);
    await page.getByRole('button', { name:'测试数据' }).click();
    await page.getByText('验证边界').waitFor();
    await page.getByText('42', { exact:true }).waitFor();
    assert.equal(await page.locator('.case-list button').count(), 2);
    for (const width of [1280,390]) {
      await page.setViewportSize({ width,height:850 });
      assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1));
    }
    await page.getByRole('button', { name:'#3' }).click();
    await page.getByText('随机求和').waitFor();
    await page.getByText('3 4').waitFor();
    await page.getByRole('button', { name:'确认发布题目' }).click();
    await page.getByText(/发布时版本/).waitFor();
    await page.locator('.monaco-editor .view-line').first().waitFor();
    assert.deepEqual(calls.filter(c => c.body).map(c => c.body), [
      { version:'initial', confirm:true }, { version:'final', confirm:true }
    ]);
  } finally { await browser.close(); }
}
replay().catch(err => { console.error(err); process.exitCode = 1; });
