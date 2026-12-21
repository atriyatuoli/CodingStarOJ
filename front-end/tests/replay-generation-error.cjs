const assert = require('node:assert/strict');
const { chromium } = require(process.env.REPLAY_PLAYWRIGHT_PATH || 'playwright');

const checkTeacherDiagnostic = async () => {
  const browser = await chromium.launch({ executablePath: process.env.REPLAY_BROWSER_PATH || undefined });
  const server = require('node:http').createServer();
  try {
    const page = await browser.newPage();
    page.setDefaultTimeout(7000);
    const id = 'apg_fixture';
    const previous = { generationId: 'apg_previous', topicHint: '历史任务：数组求和', status: 'PUBLISHED',
      createdAt: '2026-12-10T10:00:00', stage: 'PUBLICATION', problemKey: 'P00005',
      stages: [{ sequence: 1, attempt: 1, stage: 'solution_plan', status: 'COMPLETED',
        startedMs: 1797000000000, durationMs: 436 }] };
    const task = { generationId: id, topicHint: '教师故障回放', status: 'UNCERTAIN',
      stage: 'UNCERTAIN', errorMessage: 'AI:test_plan:DUPLICATE_INPUT' };
    await page.addInitScript(id => sessionStorage.setItem('codingstaroj.ai-problem-generation.current',
      JSON.stringify({ id })), id);
    await page.route(url => url.pathname.startsWith('/api/'), route => {
      assert.equal(route.request().method(), 'GET');
      const path = new URL(route.request().url()).pathname;
      const data = path === '/api/problem-tags' ? []
        : path.endsWith('/problem-generations') ? { items: [task, previous], hasMore: false }
        : path.endsWith('/apg_previous/review') ? previous : path.endsWith('/' + id + '/review') ? task : path.endsWith('/me')
        ? { id: 1, username: 'fixture', nickname: '测试教师', role: 'TEACHER' } : {};
      return route.fulfill({ json: { code: 200, message: 'ok', data } });
    });
    await page.goto('http://127.0.0.1:5173/admin/problem-generations/new');
    const drawer = page.getByRole('dialog', { name: '阶段记录' });
    const showLog = () => drawer.waitFor({ state: 'visible' });
    await page.getByRole('link', { name: /历史任务：数组求和/ }).click();
    await showLog();
    await drawer.getByText('设计算法').waitFor();
    assert.equal(await drawer.getByText('教师故障回放').count(), 0);
    assert.equal(await drawer.locator('.stage-log li').count(), 1);
    await page.getByRole('button', { name: '关闭阶段记录' }).click();
    await page.getByText('← 返回出题任务').click();
    await page.getByRole('link', { name: /教师故障回放/ }).click();
    await showLog();
    await drawer.getByText('教师故障回放').waitFor();
    await page.waitForTimeout(300);
    const rect = await drawer.boundingBox();
    assert.ok(rect.x > 0 && Math.abs(rect.x + rect.width - page.viewportSize().width) < 2);
    await page.mouse.click(12, 300);
    await drawer.waitFor({ state: 'hidden' });
    for (const rule of ['DUPLICATE_INPUT', 'PROVIDER_5XX']) {
      task.errorMessage = 'AI:test_plan:' + rule;
      await page.reload();
    await showLog();
      const alert = page.locator('.alert-error').filter({ hasText: '生成测试数据' });
      await alert.waitFor();
      const message = await alert.innerText();
      assert.ok(message.includes(rule === 'DUPLICATE_INPUT' ? '测试输入与样例或其他测试重复' : '模型服务返回了服务器错误'));
      assert.ok(message.includes(id));
      assert.equal(await page.getByRole('button', { name: '确认发布题目' }).count(), 0);
    }
    task.errorMessage = 'AI:problem_draft:INVALID_OUTPUT';
    task.stages = [{ sequence: 1, attempt: 1, stage: 'problem_draft', status: 'FAILED',
      startedMs: 1797000000000, durationMs: 1520, sample: 2, line: 2, expectedTokens: 5,
      actualTokens: 1, rule: 'TOKEN_COUNT' }];
    for (const width of [1280, 390]) {
      await page.setViewportSize({ width, height: 850 });
      await page.reload();
    await showLog();
      const log = page.locator('.stage-log');
      await log.locator('li').waitFor();
      assert.match(await log.innerText(), /样例 2 第 2 行需要 5 项，实际 1 项/);
      assert.ok(await log.evaluate(element => element.scrollWidth <= element.clientWidth));
    }
    task.stages.push({ ...task.stages[0], sequence: 2, status: 'COMPLETED', rule: null });
    await page.reload();
    await showLog();
    await page.getByText('后续已通过').waitFor();
    assert.equal(await page.locator('.stage-log .rejected').count(), 0);
    task.resumeCandidateCount = 7;
    task.stages = [{ sequence: 1, attempt: 1, stage: 'problem_draft', status: 'REUSED',
      startedMs: 1797000000000, durationMs: 0 }];
    await page.reload();
    await showLog();
    await page.getByText(/已保存 7 个阶段的结果/).waitFor();
    assert.match(await page.locator('.stage-log').innerText(), /已复用/);
    assert.match(await page.locator('.stage-log').innerText(), /未调用模型/);
    const retry = page.locator('.ai-retry');
    await retry.locator('textarea').fill('已核对调用结果');
    assert.ok(await retry.getByRole('button', { name: '确认并新建重试任务' }).isDisabled());
    await retry.locator('input[type=checkbox]').check();
    assert.ok(await retry.getByRole('button', { name: '确认并新建重试任务' }).isEnabled());
    task.status = 'FAILED';
    task.errorMessage = 'AI_TASK_FAILED';
    task.retryable = true;
    task.resumeCandidateCount = 0;
    await page.reload();
    await showLog();
    await retry.getByText(/本次将从头生成/).waitFor();
    assert.ok(await retry.getByRole('button', { name: '确认并新建重试任务' }).isDisabled());
    await retry.locator('textarea').fill('核对公开样例');
    await retry.locator('input[type=checkbox]').check();
    assert.ok(await retry.getByRole('button', { name: '确认并新建重试任务' }).isEnabled());
    task.retryable = false;
    await page.reload();
    await showLog();
    await drawer.getByText('教师故障回放').waitFor();
    assert.equal(await retry.count(), 0);
    delete task.retryable;
    task.resumeCandidateCount = 7;
    task.errorMessage = 'AI:review:REVIEW_ISSUE_TOO_LONG';
    const savedStages = task.stages;
    task.stages = [
      { ...savedStages[0], stage: 'review', status: 'CHANGES_REQUESTED', repairTargets: ['TEST_CASES', 'CORRECTNESS_EVIDENCE'] },
      { ...savedStages[0], sequence: 2, stage: 'review', status: 'FAILED', rule: 'REVIEW_ISSUE_TOO_LONG' },
    ];
    await page.reload();
    await showLog();
    await drawer.getByText('要求修改', { exact: true }).waitFor();
    await drawer.getByText(/需修改测试数据计划、正确性证据/).waitFor();
    await drawer.getByText('未取得结论', { exact: true }).waitFor();
    await retry.getByText(/重新执行沙箱/).waitFor();
    assert.equal(await drawer.getByText('后续已通过').count(), 0);
    task.errorMessage = 'AI:review:REVIEW_REJECTED';
    task.stages = task.stages.slice(0, 1);
    await page.reload();
    await showLog();
    await page.getByText(/独立审核仍要求修改/).waitFor();
    await retry.getByText(/请重新初审题面和标程/).waitFor();
    task.stages = savedStages;
    task.errorMessage = 'GENERATOR_DUPLICATE';
    await page.reload();
    await showLog();
    await retry.getByText('重新生成测试计划').waitFor();
    assert.ok(await retry.getByRole('button', { name: '确认并新建重试任务' }).isDisabled());
    task.errorMessage = 'GENERATOR_INVALID';
    task.retryable = true;
    task.stages = [{ sequence: 1, attempt: 2, stage: 'GENERATE_INPUTS', status: 'FAILED',
      startedMs: 1797000000000, durationMs: 400, quality: { round: 1, completed: 0, total: 10 } }];
    await page.reload();
    await showLog();
    await drawer.getByText(/初审已通过，准备第 1 组测试输入时失败/).waitFor();
    await retry.getByText('重试并复核输入规格').waitFor();
    await retry.locator('textarea').fill('复核零条边输入');
    await retry.locator('input[type=checkbox]').check();
    assert.ok(await retry.getByRole('button', { name: '确认并新建重试任务' }).isEnabled());
    task.retryFromTests = true;
    await page.reload();
    await showLog();
    await retry.getByText('从初审后继续').waitFor();
    assert.doesNotMatch(await retry.innerText(), /从头生成|请再次初审/);
    const resume = retry.getByRole('button', { name:'确认从测试数据开始重试' });
    assert.ok(await resume.isDisabled());
    await retry.locator('textarea').fill('仅重做数据');
    await retry.locator('input[type=checkbox]').check();
    assert.ok(await resume.isEnabled());
    task.execution = { retryGenerationId:'apg_existing', manualRetries:1, maxManualRetries:3,
      generationCalls:2, repairCalls:0 };
    await page.reload();
    await showLog();
    await retry.getByRole('button', { name:'查看已创建的重试任务' }).waitFor();
    assert.equal(await resume.count(), 0);
    delete task.execution;
    delete task.retryFromTests;
    task.stages = savedStages;
    delete task.retryable;
    task.errorMessage = 'GENERATOR_COMPILE';
    await page.reload();
    await showLog();
    await page.getByText(/测试数据生成器编译失败/).waitFor();
    assert.equal(await retry.count(), 0);
    task.status = 'UNCERTAIN';
    task.errorMessage = 'AI:problem_draft:INVALID_OUTPUT';
    delete task.resumeCandidateCount;
    await page.reload();
    await showLog();
    await page.getByText(/本次将从头生成/).waitFor();

    task.status = 'GENERATING';
    task.stage = 'GENERATE';
    task.targetLanguages = ['CPP17', 'JAVA21'];
    task.stages = [];
    const rows = ['problem_draft', 'statement_samples', 'solution_plan', 'validator', 'primary_solutions',
      'independent_solutions', 'test_plan', 'correctness_evidence', 'review'].map((stage, index) => ({
      sequence: index + 1, attempt: 1, stage, startedMs: 1797000000000 + index * 1000,
      durationMs: 500, status: 'COMPLETED',
    }));
    const event = row => `id:${row.sequence}\nevent:stage\ndata:${JSON.stringify(row)}\n\n`;
    const cursors = [];
    let mode = 'resume';
    server.on('request', (request, response) => {
      assert.equal(request.method, 'GET');
      assert.ok(request.url.startsWith('/api/admin/problem-generations/apg_fixture/events?'));
      cursors.push(request.headers['last-event-id'] ?? null);
      response.setHeader('Access-Control-Allow-Origin', 'http://127.0.0.1:5173');
      response.setHeader('Access-Control-Allow-Credentials', 'true');
      let body;
      if (mode === 'resume' && cursors.length === 1) {
        body = 'retry:800\n\n' + rows.slice(0, 5).map(event).join('');
      } else if (mode === 'resume') {
        body = rows.slice(4).map(event).join('') + 'retry:5000\n\n';
      } else if (mode === 'samples') {
        const fact = (sequence, stage, status, completed, total) => event({
          sequence, stage, status, attempt: 1, startedMs: 1797000000000, durationMs: 1500,
          quality: { round: 1, completed, total },
        });
        body = 'retry:30000\n\nevent:state\ndata:{"status":"VALIDATING","stage":"CHECK_PUBLIC_SAMPLES"}\n\n'
          + fact(1, 'DRAFT_WAIT', 'COMPLETED', 1, 1)
          + fact(2, 'DRAFT_STD_BUILD', 'COMPLETED', 1, 1)
          + fact(3, 'DRAFT_STD_RUN', 'STARTED', 0, 3)
          + fact(4, 'DRAFT_STD_RUN', 'PROGRESS', 1, 3);
      } else if (mode === 'quality') {
        const fact = (sequence, stage, status, completed, total) => event({
          sequence, stage, status, attempt: 1, startedMs: 1797000000000, durationMs: 4500,
          quality: { round: 1, completed, total },
        });
        body = 'retry:30000\n\nevent:state\ndata:{"status":"VALIDATING","stage":"TEST_DATA_CHECK"}\n\n'
          + fact(1, 'GENERATE_INPUTS', 'COMPLETED', 10, 10)
          + fact(2, 'MATERIALIZE', 'COMPLETED', 1, 1)
          + fact(3, 'INPUT_VALIDATION', 'COMPLETED', 12, 12)
          + fact(4, 'TEST_DATA_CHECK', 'STARTED', 0, 10)
          + fact(5, 'TEST_DATA_CHECK', 'PROGRESS', 6, 10);
      } else if (mode === 'gap') {
        task.stages = rows.slice(0, 3);
        body = event(rows[2]);
      } else if (mode === 'unsupported') {
        response.writeHead(503);
        return response.end();
      } else if (mode === 'terminal') {
        task.status = 'UNCERTAIN';
        body = 'event:terminal\ndata:UNCERTAIN\n\n';
      } else {
        body = 'event:revoked\ndata:denied\n\n';
      }
      response.writeHead(200, { 'Content-Type': 'text/event-stream' });
      response.end(body);
    });
    await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
    await page.addInitScript(port => {
      window.EventSource = class extends EventSource {
        constructor(path, options) { super(`http://127.0.0.1:${port}${path}`, options); }
      };
    }, server.address().port);
    const replayPort = String(server.address().port);
    await page.route(url => url.port === replayPort, route => route.continue());
    await page.reload();
    await showLog();
    await page.getByText('阶段记录 · 已完成 9 个阶段').waitFor({ timeout: 8000 });
    assert.deepEqual(cursors.slice(0, 2), [null, '5']);
    assert.equal(await page.locator('.stage-log li').count(), 9);
    mode = 'samples';
    await page.reload();
    await showLog();
    const samples = drawer.getByRole('region', { name:'公开样例验证流程' });
    await samples.getByText('1 / 3 组').waitFor();
    await samples.getByText('编译独立解').waitFor();
    assert.equal(await drawer.getByText('准备测试输入').count(), 0);
    mode = 'quality';
    for (const width of [1280, 390]) {
      await page.setViewportSize({ width, height: 850 });
      await page.reload();
    await showLog();
      const panel = page.getByRole('region', { name: '质量检查流程' });
      await panel.getByText('6 / 10 组').waitFor();
      assert.equal(await panel.locator('progress').getAttribute('value'), '6');
      assert.equal(await panel.locator('.done').count(), 3);
      assert.ok(await panel.evaluate(el => el.scrollWidth <= el.clientWidth));
      assert.equal(await drawer.locator('.stage-log li').count(), 4);
      const collapse = drawer.getByRole('button', { name:'收起任务进度' });
      await collapse.click();
      await drawer.waitFor({ state:'hidden' });
      const expand = page.getByRole('button', { name:'展开任务进度' });
      const bounds = await expand.boundingBox();
      assert.equal(bounds.x + bounds.width, width);
      await expand.click();
      await showLog();
      await panel.getByText('6 / 10 组').waitFor();
    }
    mode = 'gap';
    await page.reload();
    await showLog();
    await page.getByText('阶段记录 · 已完成 3 个阶段').waitFor();
    await page.getByText('定时更新').waitFor();
    mode = 'unsupported';
    await page.reload();
    await showLog();
    await page.getByText('定时更新').waitFor();
    await page.keyboard.press('Escape');
    await page.waitForTimeout(1800);
    assert.equal(await drawer.count(), 0);
    await page.getByRole('button', { name: /任务进度 ·/ }).click();
    await showLog();
    mode = 'terminal';
    await page.reload();
    await showLog();
    await page.locator('.alert-error').filter({ hasText: id }).waitFor();
    const count = cursors.length;
    await page.waitForTimeout(1700);
    assert.equal(cursors.length, count);
    mode = 'revoked';
    task.status = 'GENERATING';
    await page.reload();
    await page.getByText(/会话已失效或没有查看权限/).waitFor();
    assert.equal(await page.locator('.stage-log').count(), 0);
  } finally {
    await browser.close();
    server.close();
  }
};

checkTeacherDiagnostic().catch(error => { console.error(error); process.exitCode = 1; });
