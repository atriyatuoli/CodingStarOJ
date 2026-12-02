import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import ts from 'typescript';

const source = await readFile(new URL('../src/utils/problemGenerationProgress.ts', import.meta.url), 'utf8');
const compiled = ts.transpileModule(source, {
  compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 },
}).outputText;
const { problemGenerationProgress } = await import(`data:text/javascript;base64,${Buffer.from(compiled).toString('base64')}`);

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
    assert.match(known.detail, /最近记录.*执行质量检查/);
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
  for (const [stage, label] of [['MATERIALIZE', '执行质量检查'], ['DETERMINISTIC_REPAIR', '修复候选题目']]) {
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

test('worker and legacy stages select a phase and retain their specific detail', () => {
  for (const [stage, phase, detail] of [
    ['WAITING_DISPATCH', '排队与准备', '等待派发'], ['QUEUED', '排队与准备', '排队中'],
    ['WAITING_RESOURCE', '排队与准备', '等待 AI 资源'], ['PREPARING', '排队与准备', '准备执行'],
    ['GENERATE', '生成题目', '形成题目内容'], ['GENERATE_RESULT', '生成题目', '已取得候选题目'],
    ['REQUEST_CHECK', '排队与准备', '检查请求'], ['CONTENT_DESIGN', '生成题目', '形成题目内容'],
    ['STATEMENT_CHECK', '质量检查', '检查题面和样例'], ['SOLUTION_CHECK', '质量检查', '检查参考程序'],
    ['CORRECTNESS_CHECK', '质量检查', '检查正确性证据'], ['INPUT_VALIDATION', '质量检查', '检查输入合法性'],
    ['TEST_DATA_CHECK', '质量检查', '检查测试数据'], ['DIFFERENTIAL_CHECK', '质量检查', '执行多程序核对'],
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
