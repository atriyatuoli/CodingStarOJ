import type { AiGenerationLanguage, AiProblemGeneration, AiProblemStage } from '../types';

export const generationLanguages: Record<AiGenerationLanguage, string> = {
  CPP17: 'C++17', JAVA21: 'Java 21', C17: 'C17', PYTHON3: 'Python 3',
};

export const submissionLanguages = Object.keys(generationLanguages) as AiGenerationLanguage[];

export function referenceLanguage(selected: AiGenerationLanguage[]) {
  return submissionLanguages.find(language => selected.includes(language));
}

export const generationStatus: Record<AiProblemGeneration['status'], string> = {
  DRAFT_REVIEW: '待初审',
  QUEUED: '排队中', GENERATING: '生成中', VALIDATING: '校验中', REVIEW_REQUIRED: '待审核',
  PUBLISHED: '已发布', UNCERTAIN: '结果待确认', FAILED: '生成失败', EXPIRED: '已过期',
};

const checks = [
  ['GENERATE_INPUTS', '准备测试输入', '组', '检查输入规格、重复数据和生成结果的一致性。'],
  ['MATERIALIZE', '标程验证样例', '份', '创建草稿，编译标程并逐一核对公开样例。'],
  ['INPUT_VALIDATION', '校验输入合法性', '组', '运行校验器，检查公开样例和正式测试输入。'],
  ['TEST_DATA_CHECK', '生成标准答案', '组', '用已验证的标程计算并保存每组正式测试的答案。'],
  ['DIFFERENTIAL_CHECK', '多程序交叉核对', '份', '逐份运行其余解法，核对所有样例和正式测试。'],
] as const;

const publicChecks = [
  ['DRAFT_WAIT', '等待沙箱', '', '等待可用的 Docker 执行名额。'],
  ['DRAFT_STD_BUILD', '编译主标程', '份', '在沙箱中编译主标程。'],
  ['DRAFT_STD_RUN', '标程计算公开样例', '组', '逐组运行主标程，记录输出。'],
  ['DRAFT_ALT_BUILD', '编译独立解', '份', '在沙箱中编译独立解。'],
  ['DRAFT_ALT_RUN', '独立解复算公开样例', '组', '逐组核对两份程序的输出，一致后送交教师初审。'],
] as const;
const allChecks = [...checks, ...publicChecks];
const stageNames: Record<string, string> = {
  ...Object.fromEntries(allChecks.map(([key, label]) => [key, label])),
  problem_draft: '生成题面', statement_samples: '完善样例', solution_plan: '设计算法',
  correctness_evidence: '生成正确性证据', validator: '生成校验器', primary_solutions: '生成标程',
  independent_solutions: '生成独立解', test_plan: '生成测试数据', review: '审核候选题目', repair: '修复题目',
};

export function referenceFailure(rule?: string | null) {
  const match = /^REF_(JAVA21|CPP17|C17|PYTHON3)_(PRIMARY|INDEPENDENT)_(BUILD|SAMPLE|HIDDEN)_(TIME|MEMORY|OUTPUT|RUNTIME|MISMATCH|COMPILE|UNAVAILABLE)$/.exec(rule ?? '');
  if (!match) return null;
  const [, language, role, scope, reason] = match;
  const program = generationLanguages[language as AiGenerationLanguage] + (role === 'PRIMARY' ? ' 主标程' : ' 独立解');
  const step = scope === 'BUILD' ? '编译' : scope === 'SAMPLE' ? '公开样例' : '正式测试';
  const messages: Record<string, [string, string]> = {
    TIME: ['运行超时', '检查最大数据规模下的复杂度、输入输出和内存分配。'],
    MEMORY: ['内存超限', '检查数组容量、对象数量和递归深度。'],
    OUTPUT: ['输出超限', '检查输出规模、循环终止条件和调试输出。'],
    RUNTIME: ['运行异常', '检查下标边界、空值和除零条件。'],
    MISMATCH: ['输出不一致', '核对边界条件、整数溢出和题目要求的输出格式。'],
    COMPILE: ['编译失败', '核对语言版本、程序入口和依赖。'],
    UNAVAILABLE: ['沙箱结果不可用', '请联系维护人员检查评测服务，暂时无法判断程序是否正确。'],
  };
  const [title, advice] = messages[reason];
  return { program, step, title, advice, summary: `${program} · ${step} · ${title}` };
}

function failureHint(item: AiProblemStage): string {
  if (item.stage === 'DIFFERENTIAL_CHECK' && item.quality) {
    const { completed, total } = item.quality;
    const detail = referenceFailure(item.rule);
    const prefix = detail?.summary ?? '历史记录未提供具体失败原因';
    if (completed >= total) return prefix;
    return `${prefix}。已通过 ${completed} 份，第 ${completed + 1} 份核对中断，剩余 ${total - completed - 1} 份未检查。`;
  }
  if (item.quality) return `本步完成 ${item.quality.completed} / ${item.quality.total}，检查未通过。`;
  if (item.rule === 'TOKEN_COUNT' && item.sample && item.line &&
      item.expectedTokens != null && item.actualTokens != null) {
    return `样例 ${item.sample} 第 ${item.line} 行需要 ${item.expectedTokens} 项，实际 ${item.actualTokens} 项。请核对数组长度与输入规格。`;
  }
  switch (item.rule) {
    case 'REVIEW_ISSUE_TOO_LONG': return '单条审核意见超过 1,000 个字符，未取得有效结论。';
    case 'REVIEW_TARGETS_MISSING': return '审核要求修改，但没有指定要修改的部分。';
    case 'REVIEW_CONFLICT': return '审核结论与修改要求相互矛盾。';
    case 'REVIEW_INVALID': return '审核回答缺少必要字段或不符合审核规则。';
    case 'TOKEN_VALUE': case 'TOKEN_COUNT': case 'LINE_COUNT': case 'MAX_BYTES': case 'MAX_TOTAL_TOKENS':
      return '请核对输入的行数、元素数量和取值范围。';
    case 'DUPLICATE_INPUT': return '测试输入重复，请检查样例和测试数据的覆盖要求。';
    case 'EMPTY_RESPONSE': return '模型返回空内容，请检查模型服务。';
    case 'OUTPUT_TRUNCATED': return item.stage === 'test_plan'
      ? '测试数据超出模型回答长度上限。请先核对计费，再从已保存的阶段重试。'
      : '回答达到长度上限，请缩小生成规模。';
    case 'MISSING_REPAIR_INPUT_SPEC': return '修复题面时遗漏了输入规格，无法校验样例和测试数据。';
    case 'MISSING_EXECUTABLE_EVIDENCE': return '缺少可复核的正确性检查，需说明如何用现有校验器或多份解法验证。';
    case 'INVALID_JSON': case 'INVALID_SCHEMA': case 'INVALID_ENVELOPE':
      return '模型返回格式异常，请联系维护人员核对输出格式。';
    default: return '请根据任务编号查询本次调用记录。';
  }
}

const repairLabels = new Map([
  ['DRAFT', '题面与输入规格'], ['SOLUTION_PLAN', '算法与证明'], ['CORRECTNESS_EVIDENCE', '正确性证据'],
  ['VALIDATOR', '输入校验器'], ['SOLUTIONS', '标程与独立解'], ['TEST_CASES', '测试数据计划'],
]);

export function stageHistory(items: AiProblemStage[] = [], stopped = false, languages: AiGenerationLanguage[] = []) {
  const clock = (ms: number) => new Date(ms).toLocaleTimeString('zh-CN', { hour12: false });
  const rounds = new Map<string, number>();
  const executions: AiProblemStage[] = [];
  const active = new Map<string, number>();
  for (const item of items) {
    const key = `${item.attempt}/${item.stage}/${item.startedMs}/${item.quality?.round ?? 0}`;
    const start = active.get(key);
    if (item.status !== 'STARTED' && start !== undefined) {
      executions[start] = { ...item, sequence: executions[start].sequence };
      if (item.status !== 'PROGRESS') active.delete(key);
    } else {
      if (item.status === 'STARTED' || item.status === 'PROGRESS') active.set(key, executions.length);
      executions.push(item);
    }
  }
  return executions.map((item, index) => {
    const round = item.quality?.round ?? (rounds.get(item.stage) ?? 0) + 1;
    rounds.set(item.stage, round);
    const reused = item.status === 'REUSED';
    const passed = item.status === 'COMPLETED' || reused;
    const started = item.status === 'STARTED' || item.status === 'PROGRESS';
    const changes = item.status === 'CHANGES_REQUESTED';
    const edits = item.repairTargets?.map(key => repairLabels.get(key)).filter(Boolean).join('、');
    const recovered = !passed && item.stage !== 'review' && executions.slice(index + 1).some(next =>
      next.stage === item.stage && (next.status === 'COMPLETED' || next.status === 'REUSED'));
    const targets = item.stage === 'DRAFT_WAIT' ? '' : item.quality ? `${item.quality.completed} / ${item.quality.total} ${allChecks.find(([id]) => id === item.stage)?.[2] ?? ''}`
      : item.stage.endsWith('_solutions') ? languages.map(language => generationLanguages[language] ?? language).join(' · ') : '';
    return {
      sequence: item.sequence, label: stageNames[item.stage] ?? '生成阶段', round, targets,
      time: reused ? clock(item.startedMs) : started ? `${clock(item.startedMs)} 开始` : `${clock(item.startedMs)} – ${clock(item.startedMs + item.durationMs)}`,
      duration: reused ? '未调用模型' : item.durationMs < 1000 ? `${item.durationMs} 毫秒` : `${(item.durationMs / 1000).toFixed(1)} 秒`,
      status: changes ? '要求修改' : reused ? '已复用' : passed ? '已完成' : recovered ? '后续已通过'
        : started ? (stopped ? '结果未确认' : '执行中') : item.stage === 'review' ? '未取得结论' : '未通过',
      hint: changes ? (edits ? `需修改${edits}。修改后须重新校验和审核。` : '本轮候选需要修改，修改后须重新校验和审核。')
        : passed || recovered || started ? '' : failureHint(item),
    };
  });
}

export function completedStages(items: AiProblemStage[] = []) {
  const latest = new Map<string, string>();
  for (const item of items) latest.set(item.stage, item.status);
  return [...latest.values()].filter(status => status === 'COMPLETED' || status === 'REUSED').length;
}

const phases = ['排队与准备', '生成题目', '质量检查', '教师审核', '发布题目'];
export const stopStates = new Set(['DRAFT_REVIEW', 'REVIEW_REQUIRED', 'PUBLISHED', 'FAILED', 'EXPIRED', 'UNCERTAIN']);
const stages: Record<string, [number, string]> = {
  WAITING_DISPATCH: [0, '等待派发'],
  QUEUED: [0, '排队中'],
  WAITING_RESOURCE: [0, '等待 AI 资源'],
  PREPARING: [0, '准备执行'],
  REQUEST_CHECK: [0, '检查请求'],
  CONTENT_DESIGN: [1, '形成题目内容'],
  GENERATE: [1, '形成题目内容'],
  CHECK_PUBLIC_SAMPLES: [1, '正在用 Docker 运行标程，计算公开样例输出'],
  RECHECK_PUBLIC_SAMPLES: [1, '正在用独立解复算全部公开样例'],
  GENERATE_TESTS: [2, '初审已通过，正在设计正式测试数据'],
  GENERATE_RESULT: [1, '已取得候选题目'],
  MATERIALIZE: [2, '创建题目草稿并验证标程样例'],
  DETERMINISTIC_REPAIR: [2, '修复候选题目'],
  STATEMENT_CHECK: [2, '检查题面和样例'],
  SOLUTION_CHECK: [2, '检查参考程序'],
  CORRECTNESS_CHECK: [2, '检查正确性证据'],
  GENERATE_INPUTS: [2, '准备并复核测试输入'],
  INPUT_VALIDATION: [2, '检查输入合法性'],
  TEST_DATA_CHECK: [2, '使用标程生成正式测试答案'],
  DIFFERENTIAL_CHECK: [2, '执行多程序核对'],
  SEMANTIC_REVIEW: [2, '沙箱校验已通过，正在审核题意与解法'],
  REVIEW_PREPARATION: [2, '生成审核摘要'],
  PUBLICATION: [4, '发布题目'],
};

/** Use one row per check in the latest pass. Never infer completion from the current phase. */
export function qualityFlow(task: AiProblemGeneration) {
  const events = task.stages ?? [];
  const lastFact = [...events].reverse().find(event => event.quality);
  const draft = ['CHECK_PUBLIC_SAMPLES', 'RECHECK_PUBLIC_SAMPLES'].includes(task.stage)
    || (lastFact?.stage.startsWith('DRAFT_') && lastFact.status === 'FAILED');
  const definitions = draft ? publicChecks : checks;
  const latest = lastFact && definitions.some(([id]) => id === lastFact.stage) ? lastFact : undefined;
  const validating = task.status === 'VALIDATING';
  if (draft && !latest) return null;
  if (!latest && !validating) return null;
  const round = latest?.quality?.round;
  const facts = new Map<string, AiProblemStage>();
  for (const event of events) {
    if (event.quality && event.attempt === latest?.attempt && event.quality.round === round)
      facts.set(event.stage, event);
  }
  const currentIndex = definitions.findIndex(([id]) => id === task.stage);
  const rows = definitions.map(([id, label, unit, detail], index) => {
    const event = facts.get(id);
    const pending = event?.status === 'STARTED' || event?.status === 'PROGRESS';
    const state = event?.status === 'COMPLETED' ? 'done' : event?.status === 'FAILED' ? 'failed'
      : event?.status === 'CHANGES_REQUESTED' ? 'changes' : pending && !validating ? 'unknown'
      : validating && (pending || (!event && task.stage === id)) ? 'active'
      : stopStates.has(task.status) || index < currentIndex ? 'unknown' : 'waiting';
    return { id, label, unit, detail, state, event,
      failure: state === 'failed' && event?.quality && id === 'DIFFERENTIAL_CHECK' ? failureHint(event) : '' };
  });
  return { draft, round, rows, active: rows.find(row => row.state === 'active'),
    passed: rows.filter(row => row.state === 'done').length };
}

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

/**
 * The server measures elapsed time against its own task row, so its value does
 * not depend on the browser clock or on two hosts agreeing on wall time. While
 * the page polls, add the time since the last snapshot so the display keeps
 * counting between refreshes.
 */
const serverElapsed = (task: AiProblemGeneration, snapshotAge: number) => {
  const value = task.execution?.elapsedMs;
  return typeof value === 'number' && Number.isFinite(value) && value >= 0
    ? value + snapshotAge
    : NaN;
};

const elapsedTime = (task: AiProblemGeneration, clock: ProgressClock) => {
  let elapsedLabel = '任务耗时';
  let duration = NaN;
  if (task.finishedAt) {
    duration = serverDuration(task.createdAt, task.finishedAt);
    // A finished task keeps its final server-measured value even when the
    // business created_at/finished_at pair is unusable (mixed host clocks).
    if (!(duration >= 0)) duration = serverElapsed(task, 0);
  } else if (!stopStates.has(task.status)) {
    const execution = task.execution;
    duration = serverElapsed(task, clock.snapshotAge);
    if (!(duration >= 0) && execution?.deadlineAt && execution.remainingMs > 0) {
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
  let completedDraft = false;
  if (stopped) {
    active = false;
    const failedCheck = task.stages?.slice().reverse().find(row => row.quality && row.status === 'FAILED');
    if (failedCheck && task.errorMessage?.startsWith('GENERATOR_') && failedCheck.stage === 'GENERATE_INPUTS') {
      phase = 2;
      completedDraft = true;
      detail = `初审已通过，准备第 ${failedCheck.quality!.completed + 1} 组测试输入时失败`;
    } else if (record) detail = `最近记录的阶段：${record[1]}`;
    else if (task.execution?.repairCalls) {
      phase = 2;
      detail = '阶段待确认，已记录修复调用';
    } else if (task.execution?.generationCalls) {
      phase = 1;
      detail = '阶段待确认，已记录生成调用';
    } else if (task.execution?.claimAttempts) detail = '阶段待确认，已有工作进程领取任务';
    else if (task.execution?.dispatchAttempts) detail = '阶段待确认，已尝试派发任务';
  } else if (task.status === 'DRAFT_REVIEW') [phase, detail] = [2, '公开样例已通过，等待教师审核题面和标程'];
  else if (task.status === 'REVIEW_REQUIRED') [phase, detail] = [3, '等待教师审核'];
  else if (task.status === 'PUBLISHED') [phase, detail] = [phases.length, '题目已发布'];
  else if (task.status === 'EXPIRED') {
    [phase, detail] = [3, '审核已过期'];
    active = false;
  }
  const steps = phases.map((label, index) => ({
    label, state: index < phase ? 'done' : active && index === phase ? 'active' : '',
  }));
  if (task.status === 'DRAFT_REVIEW') steps[2].state = '';
  steps.splice(2, 0, { label: '题面初审', state: task.status === 'DRAFT_REVIEW' ? 'active' : phase >= 2 ? 'done' : '' });
  const lastCheck = task.stages?.slice().reverse().find(row => row.quality && row.status === 'COMPLETED' &&
    (row.stage.startsWith('DRAFT_') ? ['CHECK_PUBLIC_SAMPLES', 'RECHECK_PUBLIC_SAMPLES', 'DRAFT_REVIEW'].includes(task.stage) : phase === 2));
  return { detail, steps, latestCompleted: lastCheck ? stageNames[lastCheck.stage] : completedDraft ? '题面初审' : phases[phase - 1],
    ...elapsedTime(task, clock) };
};
