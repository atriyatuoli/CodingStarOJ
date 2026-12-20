import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import ts from 'typescript';

const source = await readFile(new URL('../src/utils/problemGenerationProgress.ts', import.meta.url), 'utf8');
const compiled = ts.transpileModule(source, {
  compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 },
}).outputText;
const { referenceLanguage, submissionLanguages, problemGenerationProgress, stageHistory, completedStages, qualityFlow, stopStates } = await import(`data:text/javascript;base64,${Buffer.from(compiled).toString('base64')}`);

test('默认开放四种提交语言，按固定顺序选一种标程语言', () => {
  assert.deepEqual(submissionLanguages, ['CPP17', 'JAVA21', 'C17', 'PYTHON3']);
  assert.equal(referenceLanguage([...submissionLanguages].reverse()), 'CPP17');
  assert.equal(referenceLanguage(['PYTHON3', 'C17', 'JAVA21']), 'JAVA21');
  assert.equal(referenceLanguage(['PYTHON3', 'C17']), 'C17');
  assert.equal(referenceLanguage(['PYTHON3']), 'PYTHON3');
});

test('交叉核对失败只标记中断的程序，旧记录不推测错误和语言', () => {
  const row = { stage: 'DIFFERENTIAL_CHECK', sequence: 1, attempt: 2, status: 'FAILED',
    startedMs: 1700000000000, durationMs: 37300, quality: { round: 2, completed: 0, total: 3 },
    rule: 'REF_JAVA21_PRIMARY_HIDDEN_TIME' };
  for (const [language, name] of [['C17', 'C17'], ['PYTHON3', 'Python 3']]) {
    const failed = { ...row, rule: `REF_${language}_INDEPENDENT_HIDDEN_TIME` };
    assert.ok(stageHistory([failed], true)[0].hint.includes(name + ' 独立解'));
  }
  const text = stageHistory([row], true)[0].hint;
  assert.match(text, /Java 21 主标程 · 正式测试 · 运行超时/);
  assert.match(text, /第 1 份核对中断，剩余 2 份未检查/);
  assert.equal(qualityFlow({status:'FAILED', stages:[row]}).rows.find(r=>r.id===row.stage).failure, text);
  assert.match(stageHistory([{...row,rule:null}], true)[0].hint, /历史记录/);
  assert.doesNotMatch(stageHistory([{...row,rule:'private-data'}], true)[0].hint, /private-data/);
});

test('初审之前只展示公开样例，待初审时停止轮询且不展示正式数据进度', () => {
  const sample = { status: 'VALIDATING', stage: 'CHECK_PUBLIC_SAMPLES' };
  assert.equal(qualityFlow(sample), null);
  const recheck = { ...sample, stage: 'RECHECK_PUBLIC_SAMPLES' };
  assert.equal(qualityFlow(recheck), null);
  assert.match(problemGenerationProgress(recheck).detail, /独立解复算/);
  assert.match(problemGenerationProgress(sample).detail, /Docker/);
  assert.match(problemGenerationProgress(sample).detail, /公开样例/);
  const draft = { status: 'DRAFT_REVIEW', stage: 'DRAFT_REVIEW' };
  assert.equal(stopStates.has(draft.status), true);
  assert.equal(qualityFlow(draft), null);
  const active = problemGenerationProgress(draft).steps.filter(s => s.state === 'active');
  assert.deepEqual(active.map(s => s.label), ['题面初审']);
});

test('公开样例逐组更新并在初审后从正式检查计数中排除', () => {
  const stages = ['STARTED', 'PROGRESS'].map((status,i) => ({
    stage:'DRAFT_STD_RUN', status, attempt:1, sequence:i+1, durationMs:1000*i, startedMs:1000,
    quality:{ round:1, completed:i, total:3 }
  }));
  const task = {status:'VALIDATING',stage:'CHECK_PUBLIC_SAMPLES',stages};
  assert.equal(qualityFlow(task).active.label, '标程计算公开样例');
  assert.equal(stageHistory(stages).length, 1);
  assert.equal(stageHistory(stages)[0].targets, '1 / 3 组');
  assert.equal(qualityFlow({...task,status:'DRAFT_REVIEW',stage:'DRAFT_REVIEW'}), null);
  assert.equal(qualityFlow({...task,stage:'GENERATE_INPUTS'}).passed, 0);
});

test('quality progress stays in one row and tracks the latest repair pass only', () => {
  const fact = (sequence, status, completed, round = 1) => ({
    sequence, attempt: 1, stage: 'TEST_DATA_CHECK', status, startedMs: 1700000000000 + round,
    durationMs: 2400, quality: { completed, total: 10, round },
  });
  const task = { status: 'VALIDATING', stage: 'TEST_DATA_CHECK', stages: [
    fact(1, 'STARTED', 0), fact(2, 'PROGRESS', 1), fact(3, 'PROGRESS', 6),
  ] };
  assert.equal(stageHistory(task.stages).length, 1);
  assert.equal(stageHistory(task.stages)[0].status, '执行中');
  assert.equal(qualityFlow(task).active.event.quality.completed, 6);
  assert.deepEqual(qualityFlow(task).rows.map(row => row.id),
    ['GENERATE_INPUTS', 'MATERIALIZE', 'INPUT_VALIDATION', 'TEST_DATA_CHECK', 'DIFFERENTIAL_CHECK']);
  assert.equal(qualityFlow(task).passed, 0);
  task.stages.push(fact(4, 'FAILED', 6));
  assert.equal(qualityFlow(task).rows[3].state, 'failed');
  task.stages.push(fact(5, 'STARTED', 0, 2), fact(6, 'COMPLETED', 10, 2));
  assert.equal(stageHistory(task.stages).length, 2);
  assert.equal(qualityFlow(task).passed, 1);
  assert.equal(qualityFlow(task).round, 2);
  assert.equal(problemGenerationProgress(task).latestCompleted, '生成标准答案');
  assert.equal(qualityFlow({ ...task, status: 'FAILED', stages: [fact(1, 'STARTED', 0)] }).active, undefined);
  assert.equal(qualityFlow({ status: 'FAILED', stages: [] }), null);
  assert.equal(qualityFlow({ status: 'VALIDATING', stage: 'DIFFERENTIAL_CHECK' }).active.label, '多程序交叉核对');
});

test('parallel branches and retries keep distinct rows and count successful stages once', () => {
  const a = { attempt: 1, sequence: 1, startedMs: 1700000000000, durationMs: 0, stage: 'primary_solutions', status: 'STARTED' };
  const b = { ...a, sequence: 2, stage: 'independent_solutions' };
  const events = [a, b, { ...b, sequence: 3, status: 'COMPLETED' }];
  const rows = stageHistory(events, false, ['CPP17', 'JAVA21', 'C17', 'PYTHON3']);
  assert.equal(rows.length, 2);
  assert.equal(rows[0].status, '执行中');
  assert.equal(rows[1].targets, 'C++17 · Java 21 · C17 · Python 3');
  assert.equal(completedStages(events), 1);
  events.push({ ...a, sequence: 4, status: 'FAILED' }, { ...a, startedMs: a.startedMs + 1, sequence: 5 },
    { ...a, startedMs: a.startedMs + 1, sequence: 6, status: 'COMPLETED' });
  assert.equal(completedStages(events), 2);
  assert.deepEqual(stageHistory(events).map(row => row.status), ['后续已通过', '已完成', '已完成']);
});

test('repair distinguishes missing input spec from absent reproducible evidence', () => {
  const row = { sequence: 1, attempt: 1, stage: 'repair', status: 'FAILED', startedMs: 1700000000000, durationMs: 1 };
  assert.match(stageHistory([{ ...row, rule: 'MISSING_REPAIR_INPUT_SPEC' }])[0].hint, /遗漏了输入规格/);
  assert.match(stageHistory([{ ...row, rule: 'MISSING_EXECUTABLE_EVIDENCE' }])[0].hint, /可复核/);
});

test('review changes are not approvals and retain invalid verdict reasons', () => {
  const row = { sequence: 1, attempt: 1, stage: 'review', status: 'FAILED', rule: 'REVIEW_ISSUE_TOO_LONG', startedMs: 1700000000000, durationMs: 1 };
  const changes = { ...row, sequence: 2, startedMs: row.startedMs + 1, status: 'CHANGES_REQUESTED',
    repairTargets: ['TEST_CASES', 'PRIVATE', 'CORRECTNESS_EVIDENCE'] };
  assert.equal(completedStages([row, changes]), 0);
  const history = stageHistory([row, changes, { ...row, sequence: 3, status: 'COMPLETED' }]);
  assert.deepEqual(history.map(r => r.status), ['未取得结论', '要求修改', '已完成']);
  assert.match(history[0].hint, /1,000/);
  assert.match(history[1].hint, /测试数据计划、正确性证据/);
  assert.doesNotMatch(history[1].hint, /PRIVATE/);
});

test('restored results count once and do not claim another model call', () => {
  const row = { sequence: 1, attempt: 1, stage: 'problem_draft', status: 'REUSED', startedMs: 1700000000000, durationMs: 0 };
  assert.equal(completedStages([row, row]), 1);
  assert.equal(stageHistory([row])[0].status, '已复用');
  assert.equal(stageHistory([row])[0].duration, '未调用模型');
  assert.equal(stageHistory([row])[0].hint, '');
});

test('sample error is actionable until a later round of the same stage passes', () => {
  const first = { stage: 'problem_draft', status: 'FAILED', rule: 'TOKEN_COUNT', sample: 2, line: 2,
    expectedTokens: 5, actualTokens: 1, startedMs: 1797000000000, durationMs: 1456 };
  assert.match(stageHistory([first])[0].hint, /样例 2 第 2 行需要 5 项，实际 1 项/);
  const rows = stageHistory([first, { ...first, stage: 'review' }, { ...first, status: 'COMPLETED' }]);
  assert.equal(rows[0].status, '后续已通过');
  assert.equal(rows[0].hint, '');
  assert.equal(rows[1].status, '未取得结论');
  assert.equal(rows[2].round, 2);
  assert.equal(rows[2].duration, '1.5 秒');
});

test('elapsed time includes queuing, freezes at completion and omits unverifiable durations', () => {
  const task = { status: 'GENERATING', stage: 'GENERATE', createdAt: '2026-12-01T01:00:00Z' };
  const now = { now: Date.parse('2026-12-01T01:01:35Z'), snapshotAge: 0, pageAge: 0 };
  assert.equal(problemGenerationProgress(task, now).elapsed, '1 分 35 秒');
  const stopped = { ...task, status: 'FAILED', finishedAt: '2026-12-01T01:00:29Z' };
  assert.equal(problemGenerationProgress(stopped, now).elapsed, '29 秒');
  for (const finishedAt of [undefined, 'invalid', '2026-12-01T00:59:00Z']) {
    assert.equal(problemGenerationProgress({ ...stopped, finishedAt }, now).elapsed, undefined);
  }
});

test('stopped tasks distinguish recorded stages and model attempts from the unknown point of failure', () => {
  for (const status of ['FAILED', 'UNCERTAIN']) {
    const stopped = { status, stage: status };
    const missing = problemGenerationProgress(stopped);
    assert.match(missing.detail, /阶段待确认/);
    assert.equal(missing.latestCompleted, undefined);
    const called = problemGenerationProgress({ ...stopped, execution: { generationCalls: 1 } });
    assert.match(called.detail, /阶段待确认.*生成调用/);
    assert.equal(called.latestCompleted, '排队与准备');
    const repair = problemGenerationProgress({ ...stopped, execution: { repairCalls: 1 } });
    assert.match(repair.detail, /阶段待确认.*修复调用/);
    assert.equal(repair.latestCompleted, '生成题目');
    const known = problemGenerationProgress({ ...stopped, stage: 'MATERIALIZE' });
    assert.match(known.detail, /最近记录.*验证标程样例/);
    assert.equal(known.latestCompleted, '生成题目');
    for (const view of [missing, called, repair, known]) {
      assert.ok(view.steps.every(step => step.state !== 'active'));
    }
  }
  const expired = problemGenerationProgress({ status: 'EXPIRED', stage: 'REVIEW_PREPARATION' });
  assert.equal(expired.latestCompleted, '质量检查');
  assert.ok(expired.steps.every(step => step.state !== 'active'));
});

test('quality checks and repair share the validation phase until the candidate passes', () => {
  const repaired = problemGenerationProgress({ status: 'GENERATING', stage: 'GENERATE_RESULT', execution: { repairCalls: 1 } });
  assert.equal(repaired.steps.find(step => step.state === 'active').label, '质量检查');
  for (const [stage, label] of [['MATERIALIZE', '创建题目草稿并验证标程样例'], ['DETERMINISTIC_REPAIR', '修复候选题目']]) {
    const view = problemGenerationProgress({ status: 'GENERATING', stage });
    assert.equal(view.detail, label);
    assert.equal(view.steps.find(step => step.state === 'active').label, '质量检查');
    assert.equal(view.latestCompleted, '生成题目');
  }
});

test('server-local timestamps use the paired deadline and remaining budget or label page waiting separately', () => {
  const task = { status: 'GENERATING', createdAt: '2026-12-01T08:00:00', stage: 'GENERATE' };
  const clock = { now: Date.parse('2026-12-01T00:01:35Z'), snapshotAge: 5000, pageAge: 8000 };
  const anchored = problemGenerationProgress({ ...task,
    execution: { deadlineAt: '2026-12-01T08:15:00', remainingMs: 810000 } }, clock);
  assert.equal(anchored.elapsed, '1 分 35 秒');
  assert.equal(anchored.elapsedLabel, '任务耗时');
  const local = problemGenerationProgress(task, clock);
  assert.equal(local.elapsed, '8 秒');
  assert.equal(local.elapsedLabel, '本页已等待');
  assert.equal(problemGenerationProgress({ ...task, status: 'FAILED', finishedAt: '2026-12-01T08:00:17' }, clock).elapsed, '17 秒');
});

test('server-measured elapsed survives refresh and disagreeing host clocks', () => {
  // Business created_at uses the JVM clock while deadline_at uses the database
  // clock. The server-measured elapsedMs keeps the display on task time across
  // refreshes instead of restarting the page-waiting fallback.
  const task = { status: 'GENERATING', stage: 'GENERATE', createdAt: '2026-12-12T19:04:33',
    execution: { deadlineAt: '2026-11-02T04:39:34', remainingMs: 1681000, elapsedMs: 95000 } };
  const clock = { now: Date.parse('2026-12-12T11:06:39Z'), snapshotAge: 5000, pageAge: 0 };
  const running = problemGenerationProgress(task, clock);
  assert.equal(running.elapsed, '1 分 40 秒');
  assert.equal(running.elapsedLabel, '任务耗时');
  const finished = problemGenerationProgress({
    ...task, status: 'FAILED', finishedAt: '2026-11-02T04:05:13' }, clock);
  assert.equal(finished.elapsed, '1 分 35 秒');
  assert.equal(finished.elapsedLabel, '任务耗时');
});

test('worker and legacy stages select a phase and retain their specific detail', () => {
  for (const [stage, phase, detail] of [
    ['WAITING_DISPATCH', '排队与准备', '等待派发'], ['QUEUED', '排队与准备', '排队中'],
    ['WAITING_RESOURCE', '排队与准备', '等待 AI 资源'], ['PREPARING', '排队与准备', '准备执行'],
    ['GENERATE', '生成题目', '形成题目内容'], ['GENERATE_RESULT', '生成题目', '已取得候选题目'],
    ['REQUEST_CHECK', '排队与准备', '检查请求'], ['CONTENT_DESIGN', '生成题目', '形成题目内容'],
    ['STATEMENT_CHECK', '质量检查', '检查题面和样例'], ['SOLUTION_CHECK', '质量检查', '检查参考程序'],
    ['CORRECTNESS_CHECK', '质量检查', '检查正确性证据'], ['INPUT_VALIDATION', '质量检查', '检查输入合法性'],
    ['TEST_DATA_CHECK', '质量检查', '使用标程生成正式测试答案'], ['DIFFERENTIAL_CHECK', '质量检查', '执行多程序核对'],
    ['PUBLICATION', '发布题目', '发布题目'],
  ]) {
    const view = problemGenerationProgress({ status: 'GENERATING', stage });
    assert.equal(view.steps.find(step => step.state === 'active')?.label, phase, stage);
    assert.equal(view.detail, detail);
  }
  const review = problemGenerationProgress({ status: 'REVIEW_REQUIRED', stage: 'REVIEW_PREPARATION' });
  assert.equal(review.detail, '等待教师审核');
  assert.equal(review.latestCompleted, '质量检查');
  const published = problemGenerationProgress({ status: 'PUBLISHED', stage: 'PUBLICATION' });
  assert.ok(published.steps.every(step => step.state === 'done'));
});
