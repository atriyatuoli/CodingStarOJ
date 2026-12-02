import type { AiProblemGeneration } from '../types';

const phases = ['排队与准备', '生成题目', '质量检查', '教师审核', '发布题目'];
export const stopStates = new Set(['REVIEW_REQUIRED', 'PUBLISHED', 'FAILED', 'EXPIRED', 'UNCERTAIN']);
const stages: Record<string, [number, string]> = {
  WAITING_DISPATCH: [0, '等待派发'],
  QUEUED: [0, '排队中'],
  WAITING_RESOURCE: [0, '等待 AI 资源'],
  PREPARING: [0, '准备执行'],
  REQUEST_CHECK: [0, '检查请求'],
  CONTENT_DESIGN: [1, '形成题目内容'],
  GENERATE: [1, '形成题目内容'],
  GENERATE_RESULT: [1, '已取得候选题目'],
  MATERIALIZE: [2, '执行质量检查'],
  DETERMINISTIC_REPAIR: [2, '修复候选题目'],
  STATEMENT_CHECK: [2, '检查题面和样例'],
  SOLUTION_CHECK: [2, '检查参考程序'],
  CORRECTNESS_CHECK: [2, '检查正确性证据'],
  INPUT_VALIDATION: [2, '检查输入合法性'],
  TEST_DATA_CHECK: [2, '检查测试数据'],
  DIFFERENTIAL_CHECK: [2, '执行多程序核对'],
  REVIEW_PREPARATION: [2, '生成审核摘要'],
  PUBLICATION: [4, '发布题目'],
};

const recordedStage = (stage?: string | null) =>
  stage && Object.prototype.hasOwnProperty.call(stages, stage) ? stages[stage] : undefined;

interface ProgressClock { now: number; snapshotAge: number; pageAge: number }
const hasOffset = (value: string) => /(?:Z|[+-]\d\d:\d\d)$/i.test(value);

/** Compare two server wall times without applying the browser's local timezone. */
const serverDuration = (start: string, end: string) => {
  if (!start || !end || hasOffset(start) !== hasOffset(end)) return NaN;
  const suffix = hasOffset(start) ? '' : 'Z';
  return Date.parse(end + suffix) - Date.parse(start + suffix);
};

const formatDuration = (milliseconds: number) => {
  const seconds = Math.floor(milliseconds / 1000);
  if (!Number.isFinite(seconds) || seconds < 0) return undefined;
  return seconds < 60 ? `${seconds} 秒` : `${Math.floor(seconds / 60)} 分 ${seconds % 60} 秒`;
};

const elapsedTime = (task: AiProblemGeneration, clock: ProgressClock) => {
  let elapsedLabel = '任务耗时';
  let duration = NaN;
  if (task.finishedAt) duration = serverDuration(task.createdAt, task.finishedAt);
  else if (!stopStates.has(task.status)) {
    const execution = task.execution;
    if (execution?.deadlineAt && execution.remainingMs > 0) {
      duration = serverDuration(task.createdAt, execution.deadlineAt) - execution.remainingMs + clock.snapshotAge;
    }
    if (!(duration >= 0) && hasOffset(task.createdAt)) duration = clock.now - Date.parse(task.createdAt);
    if (!(duration >= 0)) {
      elapsedLabel = '本页已等待';
      duration = clock.pageAge;
    }
  }
  return { elapsedLabel, elapsed: formatDuration(duration) };
};

export const problemGenerationProgress = (task: AiProblemGeneration,
  clock: ProgressClock = { now: Date.now(), snapshotAge: 0, pageAge: 0 }) => {
  const stopped = task.status === 'FAILED' || task.status === 'UNCERTAIN';
  const record = recordedStage(task.stage);
  let phase = record?.[0] ?? -1;
  let detail = record?.[1] ?? '阶段待确认';
  if (task.stage === 'GENERATE_RESULT' && task.execution?.repairCalls) {
    phase = 2;
    detail = '已取得修复后的候选题目';
  }
  let active = true;
  if (stopped) {
    active = false;
    if (record) detail = `最近记录的阶段：${record[1]}`;
    else if (task.execution?.repairCalls) {
      phase = 2;
      detail = '阶段待确认，已记录修复调用';
    } else if (task.execution?.generationCalls) {
      phase = 1;
      detail = '阶段待确认，已记录生成调用';
    } else if (task.execution?.claimAttempts) detail = '阶段待确认，已有工作进程领取任务';
    else if (task.execution?.dispatchAttempts) detail = '阶段待确认，已尝试派发任务';
  } else if (task.status === 'REVIEW_REQUIRED') [phase, detail] = [3, '等待教师审核'];
  else if (task.status === 'PUBLISHED') [phase, detail] = [phases.length, '题目已发布'];
  else if (task.status === 'EXPIRED') {
    [phase, detail] = [3, '审核已过期'];
    active = false;
  }
  const steps = phases.map((label, index) => ({
    label, state: index < phase ? 'done' : active && index === phase ? 'active' : '',
  }));
  return { detail, steps, latestCompleted: phases[phase - 1], ...elapsedTime(task, clock) };
};
