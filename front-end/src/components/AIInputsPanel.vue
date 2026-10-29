<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue';
import {
  ApiError,
  ApiNetworkError,
  createTestCaseGeneration,
  createEvaluationChangeSender,
  getTestCaseGeneration,
  promoteTestCaseCandidates,
  saveTestCaseDrafts
} from '../api/client';
import type {
  CreateTestCaseGenerationRequest,
  TestCaseCategory,
  TestCaseGeneration,
  TestCaseGenerationStatus,
  TestCaseGenerationStrategy,
  TestInputCandidate
} from '../types';
import { useProblemEvaluationChange } from '../composables/useProblemEvaluationChange';
import ProblemEvaluationProgress from './ProblemEvaluationProgress.vue';
import { aiTaskError } from '../utils/aiTaskError';
import AiTaskRetry from './AiTaskRetry.vue';

const props = defineProps<{ problemId: string }>();

const TASK_STORAGE_PREFIX = 'codingstaroj.ai-inputs.generation.';
const CREATE_STORAGE_PREFIX = 'codingstaroj.ai-inputs.create.';
const POLL_INTERVAL_MS = 1500;
const MAX_POLL_INTERVAL_MS = 12000;
const MAX_BACKOFF_EXPONENT = 3;
const MAX_CONSECUTIVE_POLL_FAILURES = 5;

const categoryOptions: TestCaseCategory[] = [
  'NORMAL',
  'BOUNDARY',
  'MINIMUM',
  'MAXIMUM',
  'RANDOM',
  'ADVERSARIAL',
  'NO_SOLUTION'
];
const strategyOptions: Array<{ value: TestCaseGenerationStrategy; label: string }> = [
  { value: 'BALANCED', label: '均衡' },
  { value: 'BOUNDARY', label: '边界' },
  { value: 'RANDOM', label: '随机' },
  { value: 'CUSTOM', label: '自定义' }
];
const terminalStatuses = new Set<TestCaseGenerationStatus>([
  'SUCCEEDED',
  'PARTIAL_SUCCESS',
  'UNCERTAIN',
  'FAILED',
  'CANCELLED'
]);

interface PendingCreateAttempt {
  idempotencyKey: string;
  signature: string;
}

const caseCount = ref(10);
const strategy = ref<TestCaseGenerationStrategy>('BALANCED');
const categories = ref<TestCaseCategory[]>(['NORMAL', 'BOUNDARY', 'MINIMUM', 'MAXIMUM']);
const avoidExistingCases = ref(true);
const seed = ref('');
const additionalRequirements = ref('');
const generationId = ref('');
const task = ref<TestCaseGeneration | null>(null);
const candidates = ref<TestInputCandidate[]>([]);
const selectedIds = ref<Set<string>>(new Set());
const reviewedIds = ref<Set<string>>(new Set());
const error = ref('');
const pollError = ref('');
const creating = ref(false);
const saving = ref(false);
const promoting = ref(false);
const saveMessage = ref('');
const copiedCandidateId = ref('');
const pollRetrying = ref(false);
const pollRetryDelayMs = ref(0);
const pollStopped = ref(false);

let pendingCreateAttempt: PendingCreateAttempt | null = null;
let pollFailureCount = 0;
let pollTimer: number | undefined;
let taskEpoch = 0;
let disposed = false;
const sendPromotion = createEvaluationChangeSender();
const { operation, unavailable, blocked, resuming, accept, refresh, resume } = useProblemEvaluationChange(() => props.problemId, loadTask);

const isTerminal = computed(() => Boolean(task.value && terminalStatuses.has(task.value.status)));
const isRunning = computed(() => Boolean(
  generationId.value && (!task.value || !terminalStatuses.has(task.value.status))
));
const selectableCandidates = computed(() => candidates.value.filter(isCandidateSelectable));
const selectedReadyCandidates = computed(() => selectableCandidates.value.filter(
  (candidate) => selectedIds.value.has(candidate.candidateId)
));
const selectedReadyIds = computed(() => selectedReadyCandidates.value.map(
  (candidate) => candidate.candidateId
));
const selectedUnsavedIds = computed(() => selectedReadyCandidates.value
  .filter((candidate) => !candidate.saved)
  .map((candidate) => candidate.candidateId));
const reviewedSelectedIds = computed(() => selectedReadyCandidates.value
  .filter((candidate) => reviewedIds.value.has(candidate.candidateId))
  .map((candidate) => candidate.candidateId));
const unreviewedSelectedCount = computed(() => (
  selectedReadyIds.value.length - reviewedSelectedIds.value.length
));
const canPromote = computed(() => selectedReadyIds.value.length > 0
  && unreviewedSelectedCount.value === 0);
const canClearTaskRecord = computed(() => Boolean(generationId.value)
  && (isTerminal.value || pollStopped.value));

function formatStatus(status: string) {
  const labels: Record<string, string> = {
    WAITING_DISPATCH: '等待派发', WAITING_RESOURCE: '等待 AI 资源', PREPARING: '准备执行', UNCERTAIN: '结果待确认',
  };
  if (labels[status]) return labels[status];
  return status.split('_').join(' ').toLowerCase().replace(/^\w/, (letter) => letter.toUpperCase());
}

function taskStorageKey(problemId: string) {
  return `${TASK_STORAGE_PREFIX}${encodeURIComponent(problemId)}`;
}

function createStorageKey(problemId: string) {
  return `${CREATE_STORAGE_PREFIX}${encodeURIComponent(problemId)}`;
}

function readStorage(key: string) {
  try {
    return window.localStorage.getItem(key);
  } catch {
    return null;
  }
}

function writeStorage(key: string, value: string) {
  try {
    window.localStorage.setItem(key, value);
  } catch {
    // The task still works for this page even when browser storage is unavailable.
  }
}

function removeStorage(key: string) {
  try {
    window.localStorage.removeItem(key);
  } catch {
    // Nothing else is required when browser storage is unavailable.
  }
}

function stopPollTimer() {
  if (pollTimer !== undefined) window.clearTimeout(pollTimer);
  pollTimer = undefined;
}

function resetTaskState() {
  taskEpoch += 1;
  stopPollTimer();
  generationId.value = '';
  task.value = null;
  candidates.value = [];
  selectedIds.value = new Set();
  reviewedIds.value = new Set();
  copiedCandidateId.value = '';
  pollError.value = '';
  pollRetrying.value = false;
  pollRetryDelayMs.value = 0;
  pollStopped.value = false;
  pollFailureCount = 0;
}

function isCandidateSelectable(candidate: TestInputCandidate) {
  const succeeded = task.value?.status === 'SUCCEEDED' || task.value?.status === 'PARTIAL_SUCCESS';
  return succeeded && candidate.validationStatus === 'READY' && !candidate.promoted;
}

function pruneCandidateState(nextCandidates: TestInputCandidate[]) {
  const selectableIds = new Set(nextCandidates.filter(isCandidateSelectable).map(
    (candidate) => candidate.candidateId
  ));
  selectedIds.value = new Set([...selectedIds.value].filter((id) => selectableIds.has(id)));
  reviewedIds.value = new Set([...reviewedIds.value].filter((id) => selectableIds.has(id)));
}

function applyTask(data: TestCaseGeneration) {
  task.value = data;
  candidates.value = data.candidates;
  pruneCandidateState(data.candidates);
}

function schedulePoll(delayMs: number) {
  stopPollTimer();
  pollRetrying.value = delayMs > POLL_INTERVAL_MS;
  pollRetryDelayMs.value = delayMs;
  pollTimer = window.setTimeout(() => {
    pollTimer = undefined;
    void loadTask();
  }, delayMs);
}

function isTemporaryPollFailure(reason: unknown) {
  if (reason instanceof ApiError) return reason.code === 429 || reason.code >= 500;
  return reason instanceof ApiNetworkError;
}

function failureMessage(reason: unknown, fallback: string) {
  return reason instanceof Error ? reason.message : fallback;
}

async function loadTask() {
  const requestedGenerationId = generationId.value;
  const requestedProblemId = props.problemId;
  const requestedEpoch = taskEpoch;
  if (!requestedGenerationId) return;

  try {
    const data = await getTestCaseGeneration(requestedGenerationId);
    if (disposed
      || requestedEpoch !== taskEpoch
      || requestedGenerationId !== generationId.value
      || requestedProblemId !== props.problemId) return;

    pollFailureCount = 0;
    pollError.value = '';
    pollRetrying.value = false;
    pollRetryDelayMs.value = 0;
    pollStopped.value = false;
    applyTask(data);
    if (!terminalStatuses.has(data.status)) schedulePoll(POLL_INTERVAL_MS);
  } catch (reason) {
    if (disposed
      || requestedEpoch !== taskEpoch
      || requestedGenerationId !== generationId.value
      || requestedProblemId !== props.problemId) return;

    const message = failureMessage(reason, '生成任务加载失败');
    if (!isTemporaryPollFailure(reason)) {
      pollError.value = `${message}。自动轮询已停止，可手动重试或清除记录。`;
      pollRetrying.value = false;
      pollRetryDelayMs.value = 0;
      pollStopped.value = true;
      return;
    }

    pollFailureCount += 1;
    if (pollFailureCount >= MAX_CONSECUTIVE_POLL_FAILURES) {
      pollError.value = `${message}。连续失败 ${pollFailureCount} 次，自动轮询已停止，可手动重试或清除记录。`;
      pollRetrying.value = false;
      pollRetryDelayMs.value = 0;
      pollStopped.value = true;
      return;
    }

    const delay = Math.min(
      POLL_INTERVAL_MS * (2 ** Math.min(pollFailureCount, MAX_BACKOFF_EXPONENT)),
      MAX_POLL_INTERVAL_MS
    );
    pollError.value = `${message}，将在 ${Math.ceil(delay / 1000)} 秒后重试。`;
    schedulePoll(delay);
  }
}

function activateGeneration(id: string, initialTask: TestCaseGeneration | null = null) {
  resetTaskState();
  generationId.value = id;
  task.value = initialTask;
  writeStorage(taskStorageKey(props.problemId), id);
  void loadTask();
}

function restoreTask(problemId: string) {
  resetTaskState();
  error.value = '';
  saveMessage.value = '';
  pendingCreateAttempt = null;
  const storedGenerationId = readStorage(taskStorageKey(problemId))?.trim();
  if (!storedGenerationId) return;
  generationId.value = storedGenerationId;
  void loadTask();
}

function clearTaskRecord() {
  if (!canClearTaskRecord.value) return;
  removeStorage(taskStorageKey(props.problemId));
  resetTaskState();
  error.value = '';
  saveMessage.value = '已清除本题的 AI 生成任务记录。';
}

function retryTask() {
  if (!generationId.value || !pollStopped.value) return;
  stopPollTimer();
  pollFailureCount = 0;
  pollError.value = '';
  pollRetrying.value = false;
  pollRetryDelayMs.value = 0;
  pollStopped.value = false;
  void loadTask();
}

function createIdempotencyKey() {
  const randomId = window.crypto?.randomUUID?.()
    ?? `${Date.now()}-${Math.random().toString(16).slice(2)}`;
  return `ai-test-${randomId}`;
}

function getIdempotencyKey(problemId: string, payload: CreateTestCaseGenerationRequest) {
  const signature = JSON.stringify(payload);
  if (pendingCreateAttempt?.signature === signature) return pendingCreateAttempt.idempotencyKey;

  const storedAttempt = readStorage(createStorageKey(problemId));
  if (storedAttempt) {
    try {
      const parsed = JSON.parse(storedAttempt) as PendingCreateAttempt;
      if (parsed.signature === signature && parsed.idempotencyKey) {
        pendingCreateAttempt = parsed;
        return parsed.idempotencyKey;
      }
    } catch {
      removeStorage(createStorageKey(problemId));
    }
  }

  pendingCreateAttempt = { signature, idempotencyKey: createIdempotencyKey() };
  writeStorage(createStorageKey(problemId), JSON.stringify(pendingCreateAttempt));
  return pendingCreateAttempt.idempotencyKey;
}

function clearIdempotencyKey(problemId: string, idempotencyKey: string) {
  if (pendingCreateAttempt?.idempotencyKey === idempotencyKey) pendingCreateAttempt = null;
  const storedAttempt = readStorage(createStorageKey(problemId));
  if (!storedAttempt) return;
  try {
    const parsed = JSON.parse(storedAttempt) as PendingCreateAttempt;
    if (parsed.idempotencyKey === idempotencyKey) removeStorage(createStorageKey(problemId));
  } catch {
    removeStorage(createStorageKey(problemId));
  }
}

watch(() => props.problemId, restoreTask, { immediate: true });

onBeforeUnmount(() => {
  disposed = true;
  taskEpoch += 1;
  stopPollTimer();
});

function toggleCategory(category: TestCaseCategory) {
  categories.value = categories.value.includes(category)
    ? categories.value.filter((item) => item !== category)
    : [...categories.value, category];
}

async function generate() {
  if (saving.value || promoting.value) return;
  if (categories.value.length === 0) {
    error.value = '请至少选择一个数据类型。';
    return;
  }

  const payload: CreateTestCaseGenerationRequest = {
    caseCount: caseCount.value,
    strategy: strategy.value,
    categories: categories.value,
    avoidExistingCases: avoidExistingCases.value
  };
  if (seed.value.trim()) {
    const parsedSeed = Number(seed.value);
    if (!Number.isSafeInteger(parsedSeed)) {
      error.value = '随机种子必须是 JavaScript 可安全表示的整数。';
      return;
    }
    payload.seed = parsedSeed;
  }
  if (additionalRequirements.value.trim()) {
    payload.additionalRequirements = additionalRequirements.value.trim();
  }

  const problemId = props.problemId;
  const idempotencyKey = getIdempotencyKey(problemId, payload);
  creating.value = true;
  error.value = '';
  saveMessage.value = '';
  try {
    const created = await createTestCaseGeneration(problemId, payload, idempotencyKey);
    const initialTask: TestCaseGeneration = {
      ...created,
      stage: 'QUEUED',
      generatedCount: 0,
      validCount: 0,
      candidates: [],
      warnings: []
    };
    writeStorage(taskStorageKey(problemId), created.generationId);
    clearIdempotencyKey(problemId, idempotencyKey);
    if (props.problemId === problemId) activateGeneration(created.generationId, initialTask);
  } catch (reason) {
    error.value = failureMessage(reason, '生成任务创建失败');
  } finally {
    creating.value = false;
  }
}

function openRetry(id: string) {
  writeStorage(taskStorageKey(props.problemId), id);
  activateGeneration(id);
}

function toggleCandidate(candidateId: string) {
  const candidate = candidates.value.find((item) => item.candidateId === candidateId);
  if (!candidate || !isCandidateSelectable(candidate)) return;
  const next = new Set(selectedIds.value);
  if (next.has(candidateId)) next.delete(candidateId);
  else next.add(candidateId);
  selectedIds.value = next;
}

function toggleReviewed(candidateId: string) {
  const candidate = candidates.value.find((item) => item.candidateId === candidateId);
  if (!candidate || !isCandidateSelectable(candidate)) return;
  const next = new Set(reviewedIds.value);
  if (next.has(candidateId)) next.delete(candidateId);
  else next.add(candidateId);
  reviewedIds.value = next;
}

function updateLocalCandidates(nextCandidates: TestInputCandidate[]) {
  candidates.value = nextCandidates;
  if (task.value) task.value = { ...task.value, candidates: nextCandidates };
  pruneCandidateState(nextCandidates);
}

async function saveDrafts() {
  const targetGenerationId = generationId.value;
  const candidateIds = [...selectedUnsavedIds.value];
  if (!targetGenerationId || creating.value || isRunning.value || candidateIds.length === 0) return;

  saving.value = true;
  error.value = '';
  saveMessage.value = '';
  try {
    const result = await saveTestCaseDrafts(targetGenerationId, candidateIds);
    if (targetGenerationId !== generationId.value) return;
    const savedIds = new Set(candidateIds);
    updateLocalCandidates(candidates.value.map((candidate) => savedIds.has(candidate.candidateId)
      ? { ...candidate, saved: true }
      : candidate));
    saveMessage.value = `${result.savedCount} 个输入已保存为草稿，仍可继续审核并加入评测。`;
  } catch (reason) {
    error.value = failureMessage(reason, '草稿保存失败');
  } finally {
    saving.value = false;
  }
}

async function promoteCandidates() {
  const targetGenerationId = generationId.value;
  const candidateIds = [...reviewedSelectedIds.value];
  if (!targetGenerationId || creating.value || isRunning.value || !canPromote.value || blocked.value) return;

  promoting.value = true;
  error.value = '';
  saveMessage.value = '';
  try {
    const result = await sendPromotion(JSON.stringify([targetGenerationId, candidateIds]),
      (key) => promoteTestCaseCandidates(targetGenerationId, candidateIds, true, key));
    if (targetGenerationId !== generationId.value) return;
    accept(result.operation);
    saveMessage.value = result.operation?.effective ? `${result.promotedCount} 个已审核输入已加入正式测试数据。` : '审核入库请求已受理，测试点将在重测协调完成后生效。';
    await loadTask();
  } catch (reason) {
    error.value = failureMessage(reason, '候选数据发布失败');
    void refresh();
  } finally {
    promoting.value = false;
  }
}

async function copyInput(candidate: TestInputCandidate) {
  try {
    await navigator.clipboard.writeText(candidate.inputData);
    copiedCandidateId.value = candidate.candidateId;
    window.setTimeout(() => {
      if (copiedCandidateId.value === candidate.candidateId) copiedCandidateId.value = '';
    }, 1600);
  } catch {
    error.value = '输入复制失败';
  }
}
</script>
<template>
  <div class="ai-inputs">
    <div class="workspace-subhead">
      <div>
        <h3>AI 测试数据</h3>
        <p>根据题面自动生成候选输入，逐条审核后再加入正式评测。</p>
      </div>
      <span class="workflow-step">辅助工具</span>
    </div>
    <div class="ai-config content-panel">
      <div class="form-grid form-grid-limits">
        <label class="form-field">
          <span>生成数量</span>
          <input v-model.number="caseCount" type="number" min="1" max="20" @change="caseCount = Math.min(20, Math.max(1, caseCount || 1))" />
        </label>
        <label class="form-field">
          <span>随机种子 <small>可选</small></span>
          <input v-model="seed" type="number" placeholder="自动生成" />
        </label>
      </div>
      <fieldset class="form-fieldset">
        <legend>生成策略</legend>
        <div class="strategy-options">
          <button v-for="option in strategyOptions" :key="option.value" type="button" :class="{ active: strategy === option.value }" @click="strategy = option.value">{{ option.label }}</button>
        </div>
      </fieldset>
      <fieldset class="form-fieldset">
        <legend>数据类型</legend>
        <div class="category-grid">
          <label v-for="category in categoryOptions" :key="category" class="check-control">
            <input type="checkbox" :checked="categories.includes(category)" @change="toggleCategory(category)" />
            <span>{{ formatStatus(category) }}</span>
          </label>
        </div>
      </fieldset>
      <label class="check-control avoid-control">
        <input v-model="avoidExistingCases" type="checkbox" />
        <span>避免与已有测试数据重复</span>
      </label>
      <label class="form-field">
        <span>补充要求 <small>可选</small></span>
        <textarea v-model="additionalRequirements" rows="3" maxlength="1000" placeholder="描述希望重点覆盖的边界、形状或约束。" />
      </label>
      <button class="button button-primary" :disabled="creating || saving || promoting || isRunning" @click="generate">
        {{ creating ? '创建任务中...' : isRunning ? '生成中...' : '开始生成' }}
      </button>
    </div>

    <div v-if="error" class="alert alert-error">{{ error }}</div>
    <div v-if="pollError" class="alert alert-error" aria-live="polite">{{ pollError }}</div>
    <div v-if="saveMessage" class="alert alert-success">{{ saveMessage }}</div>
    <ProblemEvaluationProgress :operation="operation" :unavailable="unavailable" :resuming="resuming" @resume="resume" @refresh="refresh" />
    <div v-if="generationId" class="generation-status" aria-live="polite">
      <div>
        <span :class="['status-dot', `status-${(task?.status || 'queued').toLowerCase()}`]" />
        <strong>{{ task ? formatStatus(task.stage || task.status) : pollRetrying ? '重新连接中' : '加载任务中' }}</strong>
      </div>
      <template v-if="task">
        <span>{{ task.generatedCount }} / {{ task.requestedCount }} 已生成</span>
        <span>{{ task.validCount }} 条可用</span>
      </template>
      <template v-else>
        <span>{{ pollRetrying ? `${Math.ceil(pollRetryDelayMs / 1000)} 秒后重试` : '读取任务状态' }}</span>
        <span class="generation-id">{{ generationId }}</span>
      </template>
      <div v-if="pollStopped || canClearTaskRecord" class="generation-actions">
        <button v-if="pollStopped" type="button" class="text-button clear-task-button" :disabled="creating || saving || promoting" @click="retryTask">立即重试</button>
        <button v-if="canClearTaskRecord" type="button" class="text-button clear-task-button" :disabled="creating || saving || promoting" @click="clearTaskRecord">清除记录</button>
      </div>
    </div>
    <div v-if="task?.errorMessage" :class="['alert', task.stage === 'WAITING_RESOURCE' ? 'alert-info' : 'alert-error']">{{ aiTaskError(task.errorMessage) }}</div>
    <AiTaskRetry v-if="task" :generation-id="task.generationId" :status="task.status" :execution="task.execution" kind="INPUT" @retried="openRetry" />
    <div v-for="warning in task?.warnings" :key="warning" class="warning-message">{{ warning }}</div>

    <details v-if="task?.knowledgeRetrieval?.status === 'HIT'" class="knowledge-references content-panel">
      <summary>已参考 {{ task.knowledgeRetrieval.sources.length }} 条知识资料</summary>
      <ul>
        <li v-for="source in task.knowledgeRetrieval.sources" :key="source.id">
          <strong>{{ source.title }}</strong>
          <small>{{ source.source }} · 版本 {{ source.revision }}</small>
        </li>
      </ul>
      <p>资料用于辅助覆盖规划，候选数据仍需逐条审核。</p>
    </details>
    <div v-else-if="task?.knowledgeRetrieval?.status === 'UNAVAILABLE'" class="warning-message">
      知识库暂时不可用，本次生成沿用题面与输入规范完成。
    </div>
    <div v-else-if="task?.knowledgeRetrieval?.status === 'EMPTY'" class="warning-message">
      未检索到相关知识资料，本次生成依据题面与输入规范完成。
    </div>
    <p v-else-if="task?.knowledgeRetrieval?.status === 'DISABLED'" class="form-hint">
      本次未启用知识检索，候选仍需验证与审核。
    </p>
    <p v-else-if="task && !isRunning && !task.knowledgeRetrieval" class="form-hint">
      此任务暂无可用的知识检索摘要。
    </p>

    <section v-if="candidates.length" class="candidate-section content-panel">
      <div class="candidate-toolbar">
        <strong class="review-heading">候选审核</strong>
        <span class="review-summary">已选 {{ selectedReadyIds.length }} 条，已审核 {{ reviewedSelectedIds.length }} 条</span>
        <div class="candidate-actions">
          <button class="button button-secondary" :disabled="creating || isRunning || saving || promoting || !selectedUnsavedIds.length" @click="saveDrafts">
            {{ saving ? '保存中...' : `保存草稿（${selectedUnsavedIds.length}）` }}
          </button>
          <button class="button button-primary" :disabled="creating || isRunning || saving || promoting || !canPromote || blocked" @click="promoteCandidates">
            {{ promoting ? '发布中...' : `加入评测（${reviewedSelectedIds.length}）` }}
          </button>
        </div>
        <p v-if="selectedReadyIds.length && unreviewedSelectedCount" class="review-reminder">
          还有 {{ unreviewedSelectedCount }} 条已选数据未完成逐条审核。
        </p>
      </div>
      <div class="candidate-list">
        <article
          v-for="(candidate, index) in candidates"
          :key="candidate.candidateId"
          :class="['candidate-item', { 'candidate-saved': candidate.saved, 'candidate-reviewed': reviewedIds.has(candidate.candidateId) }]"
        >
          <div class="candidate-heading">
            <label class="candidate-select">
              <input type="checkbox" :checked="selectedIds.has(candidate.candidateId)" :disabled="!isCandidateSelectable(candidate)" @change="toggleCandidate(candidate.candidateId)" />
              <span>#{{ index + 1 }}</span>
            </label>
            <span class="category-label">{{ formatStatus(candidate.category) }}</span>
            <span :class="['validation-label', `validation-${candidate.validationStatus.toLowerCase()}`]">
              {{ candidate.promoted ? `正式测试点 #${candidate.promotedCaseIndex}` : candidate.saved ? '已保存草稿' : formatStatus(candidate.validationStatus) }}
            </span>
            <label v-if="isCandidateSelectable(candidate)" class="check-control review-control">
              <input type="checkbox" :checked="reviewedIds.has(candidate.candidateId)" @change="toggleReviewed(candidate.candidateId)" />
              <span>已逐条审核</span>
            </label>
            <span v-else-if="candidate.reviewedAt" class="reviewed-label">已审核</span>
            <button type="button" class="copy-button" @click="copyInput(candidate)">
              {{ copiedCandidateId === candidate.candidateId ? '已复制' : '复制输入' }}
            </button>
          </div>
          <div class="candidate-output-grid">
            <label>
              <span>输入</span>
              <textarea :value="candidate.inputData || '（空输入）'" class="candidate-input" :aria-label="`第 ${index + 1} 条候选输入`" readonly spellcheck="false" />
            </label>
            <label>
              <span>期望输出</span>
              <textarea :value="candidate.expectedOutput || '（未生成）'" class="candidate-input candidate-output" :aria-label="`第 ${index + 1} 条候选输出`" readonly spellcheck="false" />
            </label>
          </div>
          <p v-if="candidate.explanation" class="candidate-explanation">{{ candidate.explanation }}</p>
          <div v-if="candidate.coveredRisks.length" class="risk-list">
            <span v-for="risk in candidate.coveredRisks" :key="risk">{{ risk }}</span>
          </div>
          <p v-for="warning in candidate.warnings" :key="warning" class="candidate-warning">{{ warning }}</p>
          <details v-if="candidate.validationDetail" class="validation-detail">
            <summary>查看校验详情</summary>
            <pre>{{ candidate.validationDetail }}</pre>
          </details>
        </article>
      </div>
    </section>
    <div v-if="task && !isRunning && !candidates.length && !task.errorMessage" class="empty-state">
      <strong>没有返回候选输入</strong>
      <span>可以调整策略和数据类型后重新生成。</span>
    </div>
  </div>
</template>

<style scoped>
.knowledge-references {
  padding: 16px;
}

.knowledge-references summary {
  cursor: pointer;
  font-weight: 600;
}

.knowledge-references ul {
  display: grid;
  gap: 12px;
  margin: 16px 0;
  padding-left: 20px;
}

.knowledge-references small {
  display: block;
  overflow-wrap: anywhere;
  color: var(--text-secondary);
}

.knowledge-references p {
  margin: 0;
  color: var(--text-secondary);
  font-size: .86rem;
  line-height: 1.6;
}

.generation-status {
  grid-template-columns: minmax(0, 1.2fr) repeat(2, auto) auto;
}

.generation-id {
  max-width: 210px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.clear-task-button {
  white-space: nowrap;
}

.generation-actions {
  justify-content: flex-end;
}

.candidate-toolbar {
  display: grid;
  grid-template-columns: auto minmax(150px, 1fr) auto;
}

.candidate-actions {
  display: flex;
  gap: 8px;
}

.review-summary {
  color: var(--muted);
  font-size: .74rem;
}

.review-heading {
  color: var(--text-strong);
  font-size: .78rem;
}

.review-reminder {
  grid-column: 1 / -1;
  margin: 0;
  color: #b54708;
  font-size: .74rem;
}

.candidate-item.candidate-reviewed {
  box-shadow: inset 3px 0 #16a34a;
}

.review-control {
  margin-left: auto;
  color: #166534;
  white-space: nowrap;
}

.reviewed-label {
  margin-left: auto;
  color: #166534;
  font-size: .72rem;
  font-weight: 600;
}

@media (max-width: 760px) {
  .generation-status,
  .candidate-toolbar {
    grid-template-columns: 1fr;
  }

  .candidate-actions {
    flex-wrap: wrap;
  }

  .review-control,
  .reviewed-label {
    margin-left: 0;
  }
}
</style>
