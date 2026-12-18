<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import {
  ApiError,
  confirmAiProblemGenerationPublication,
  createAiProblemGeneration,
  getAiProblemGeneration,
  openGenerationEvents,
  probeAiProblemGeneration,
} from '../../api/client';
import type {
  AiProblemGeneration,
  AiProblemStage,
  CreateAiProblemGenerationRequest,
  AiGenerationLanguage,
} from '../../types';
import { completedStages, generationStatus, problemGenerationProgress, stageHistory, stopStates } from '../../utils/problemGenerationProgress';
import { aiTaskError } from '../../utils/aiTaskError';
import AiTaskRetry from '../../components/ai/AiTaskRetry.vue';
import GenerationTaskList from '../../components/ai/GenerationTaskList.vue';
import GenerationQualityChecks from '../../components/ai/GenerationQualityChecks.vue';

const drawer = ref<HTMLDialogElement>();
const drawerOpen = ref(false);
const selectedId = ref('');
const detailError = ref('');
const listVersion = ref(0);

const STORAGE_KEY = 'codingstaroj.ai-problem-generation.current';
const topicHint = ref('');
const difficulty = ref<CreateAiProblemGenerationRequest['difficulty']>('MEDIUM');
const targetLanguages = ref<AiGenerationLanguage[]>(['CPP17', 'JAVA21']);
const testCaseCount = ref(10);
const additionalRequirements = ref('');
const seed = ref('');
const task = ref<AiProblemGeneration | null>(null);
const loading = ref(false);
const publishLoading = ref(false);
const error = ref('');
const pollingMessage = ref('');
const checkingModel = ref(false);
const modelCheckMessage = ref('');

async function checkModel() {
  if (checkingModel.value) return;
  checkingModel.value = true;
  modelCheckMessage.value = '';
  try {
    const result = await probeAiProblemGeneration();
    modelCheckMessage.value = result.message;
  } catch (failure) {
    if (failure instanceof ApiError && failure.code === 429) {
      modelCheckMessage.value = '模型检查过于频繁或服务繁忙，请稍后再试。';
    } else {
      modelCheckMessage.value = failure instanceof Error ? failure.message : '模型能力检查未完成';
    }
  } finally { checkingModel.value = false; }
}
let timer: number | undefined;
let pollFailures = 0;
let pollingVersion = 0;
let stream: EventSource | undefined;
const connection = ref('');

const tick = ref(0);
let openedAt = 0;
let receivedAt = 0;
watch(task, (current, previous) => {
  receivedAt = performance.now();
  if (current?.generationId !== previous?.generationId) openedAt = receivedAt;
  tick.value = receivedAt;
}, { flush: 'sync' });
watch(() => Boolean(task.value && !stopStates.has(task.value.status)), (running, _, onCleanup) => {
  if (!running) return;
  const interval = window.setInterval(() => { tick.value = performance.now(); }, 1000);
  onCleanup(() => window.clearInterval(interval));
});
const running = computed(() => !!task.value && !stopStates.has(task.value.status));
const historyRows = computed(() => stageHistory(task.value?.stages ?? [], !running.value, task.value?.targetLanguages));
const completedCount = computed(() => completedStages(task.value?.stages));
const progress = computed(() => task.value && problemGenerationProgress(task.value, {
  now: Date.now(),
  snapshotAge: tick.value - receivedAt,
  pageAge: tick.value - openedAt,
}));

function toggleLanguage(language: AiGenerationLanguage) {
  const next = new Set(targetLanguages.value);
  if (next.has(language)) {
    if (next.size === 1) return;
    next.delete(language);
  } else {
    next.add(language);
  }
  targetLanguages.value = [...next];
}

function stopPolling() {
  pollingVersion++;
  stream?.close();
  stream = undefined;
  connection.value = '';
  if (timer !== undefined) window.clearTimeout(timer);
  timer = undefined;
}

function saveCurrentTask(id: string, idempotencyKey: string) {
  sessionStorage.setItem(STORAGE_KEY, JSON.stringify({ id, idempotencyKey }));
}

function clearCurrentTask() {
  sessionStorage.removeItem(STORAGE_KEY);
}

function nextPollDelay() {
  return Math.min(8000, 1600 * Math.max(1, pollFailures));
}

function closeDrawer() {
  if (!drawerOpen.value) return;
  stopPolling();
  drawerOpen.value = false;
  drawer.value?.close();
  task.value = null;
  selectedId.value = '';
  detailError.value = '';
  pollingMessage.value = '';
  clearCurrentTask();
}

function revokeAccess() {
  if (drawerOpen.value) listVersion.value++;
  closeDrawer();
  clearCurrentTask();
  error.value = '会话已失效或没有查看权限，请重新登录后查看任务。';
}

function observe(id: string) {
  stopPolling();
  if (!running.value) return;
  const version = pollingVersion;
  pollFailures = 0;
  const current = () => version === pollingVersion && task.value?.generationId === id;
  async function refresh() {
    if (!current()) return;
    try {
      const next = await getAiProblemGeneration(id);
      if (!current()) return;
      task.value = next;
      pollFailures = 0;
      pollingMessage.value = '';
      if (!running.value) { stopPolling(); return; }
    } catch (reason) {
      if (!current()) return;
      if (reason instanceof ApiError && [401, 403, 404].includes(reason.code)) {
        revokeAccess();
        return;
      }
      pollFailures += 1;
      pollingMessage.value = reason instanceof Error ? reason.message : '任务状态加载失败';
    }
    timer = window.setTimeout(refresh, nextPollDelay());
  }
  function fallback() {
    if (!current()) return;
    stream?.close();
    stream = undefined;
    window.clearTimeout(timer);
    connection.value = '定时更新';
    void refresh();
  }
  function connect() {
    if (!current()) return;
    const items = task.value?.stages ?? [];
    let source: EventSource;
    try {
      source = openGenerationEvents(id, items[items.length - 1]?.sequence ?? 0);
    } catch { fallback(); return; }
    stream = source;
    connection.value = '正在连接';
    const live = () => current() && source === stream;
    const arm = () => {
      window.clearTimeout(timer);
      timer = window.setTimeout(() => { if (live()) fallback(); }, 18000);
    };
    arm();
    source.onopen = () => { if (live()) connection.value = '实时更新'; };
    source.onerror = () => {
      if (!live()) return;
      if (source.readyState === EventSource.CLOSED) fallback();
      else connection.value = '正在重连';
    };
    source.addEventListener('stage', event => {
      if (!live() || !task.value) return;
      try {
        const row = JSON.parse(event.data) as AiProblemStage;
        const rows = task.value.stages ?? [];
        if (row.sequence <= rows.length) return;
        if (row.sequence !== rows.length + 1 || Number(event.lastEventId) !== row.sequence) {
          fallback();
          return;
        }
        task.value.stages = [...rows, row];
        arm();
      } catch { fallback(); }
    });
    source.addEventListener('snapshot', event => {
      if (!live() || !task.value) return;
      try {
        const rows = JSON.parse(event.data) as AiProblemStage[];
        if (!Array.isArray(rows) || rows.length !== Number(event.lastEventId) ||
            rows.some((row, index) => row.sequence !== index + 1)) { fallback(); return; }
        task.value.stages = rows;
        arm();
      } catch { fallback(); }
    });
    source.addEventListener('state', event => {
      if (!live() || !task.value) return;
      try {
        const state = JSON.parse(event.data);
        if (['QUEUED', 'GENERATING', 'VALIDATING'].includes(state.status) && typeof state.stage === 'string') {
          task.value.status = state.status;
          task.value.stage = state.stage;
        }
        arm();
      } catch { fallback(); }
    });
    source.addEventListener('heartbeat', () => { if (live()) arm(); });
    source.addEventListener('renew', () => {
      if (!live()) return;
      source.close();
      connect();
    });
    source.addEventListener('terminal', () => { if (live()) fallback(); });
    source.addEventListener('revoked', () => { if (live()) revokeAccess(); });
  }
  connect();
}

async function openTask(id: string, key = '') {
  stopPolling();
  const version = pollingVersion;
  selectedId.value = id;
  task.value = null;
  pollingMessage.value = '';
  detailError.value = '';
  drawerOpen.value = true;
  if (!drawer.value?.open) drawer.value?.showModal();
  saveCurrentTask(id, key);
  try {
    const next = await getAiProblemGeneration(id);
    if (version !== pollingVersion) return;
    task.value = next;
    observe(id);
  } catch (reason) {
    if (version !== pollingVersion) return;
    if (reason instanceof ApiError && [401, 403].includes(reason.code)) {
      revokeAccess();
      return;
    }
    detailError.value = reason instanceof ApiError && reason.code === 404
      ? '任务不存在或无权查看。' : '任务详情暂时无法加载，请重试。';
  }
}

async function start() {
  if (loading.value) return;
  error.value = '';
  pollingMessage.value = '';
  if (topicHint.value.trim().length < 8) {
    error.value = '请先描述题目方向，至少输入 8 个字符。';
    return;
  }
  if (!Number.isInteger(testCaseCount.value) || testCaseCount.value < 8 || testCaseCount.value > 30) {
    error.value = '正式测试数据数量必须在 8 到 30 之间。';
    return;
  }
  loading.value = true;
  stopPolling();
  const version = pollingVersion;
  task.value = null;
  try {
    const payload: CreateAiProblemGenerationRequest = {
      topicHint: topicHint.value.trim(),
      difficulty: difficulty.value,
      targetLanguages: [...targetLanguages.value],
      testCaseCount: testCaseCount.value,
      additionalRequirements: additionalRequirements.value.trim() || undefined,
      seed: seed.value.trim() ? Number(seed.value) : undefined,
    };
    if (payload.seed !== undefined && !Number.isSafeInteger(payload.seed)) {
      error.value = '随机种子必须是安全范围内的整数。';
      return;
    }
    const idempotencyKey = `apg-${Date.now()}-${Math.random().toString(16).slice(2)}`;
    const created = await createAiProblemGeneration(payload, idempotencyKey);
    if (version !== pollingVersion) return;
    listVersion.value++;
    await openTask(created.generationId, idempotencyKey);
  } catch (reason) {
    error.value = reason instanceof Error ? reason.message : '自动出题任务创建失败';
  } finally {
    loading.value = false;
  }
}

async function publish() {
  if (!task.value || task.value.status !== 'REVIEW_REQUIRED' || publishLoading.value) return;
  publishLoading.value = true;
  detailError.value = '';
  const activeVersion = pollingVersion;
  const id = task.value.generationId;
  try {
    const version = task.value.currentVersion ?? task.value.version;
    const idempotencyKey = `publish-${id}-${String(version ?? 'current')}`;
    await confirmAiProblemGenerationPublication(
      id,
      { version, confirm: true },
      idempotencyKey,
    );
    if (activeVersion !== pollingVersion) return;
    const published = await getAiProblemGeneration(id);
    if (activeVersion === pollingVersion) task.value = published;
  } catch (reason) {
    if (activeVersion === pollingVersion) detailError.value = reason instanceof Error ? reason.message : '题目发布失败';
  } finally {
    publishLoading.value = false;
  }
}

function openRetry(id: string, key: string) {
  listVersion.value++;
  void openTask(id, key);
}

onMounted(() => {
  try {
    const saved = JSON.parse(sessionStorage.getItem(STORAGE_KEY) || 'null');
    if (typeof saved?.id === 'string' && saved.id) void openTask(saved.id, saved.idempotencyKey);
  } catch { clearCurrentTask(); }
});
onBeforeUnmount(stopPolling);
</script>

<template>
  <div class="page-stack ai-problem-generation-page">
    <header class="admin-page-header">
      <div>
        <p class="page-kicker">AI 出题实验室</p>
        <h1>自动生成 XCPC 题目</h1>
        <p class="page-subtitle">系统自动检查题面、样例、程序和测试数据，教师确认后才会公开题目。</p>
        <div class="model-check">
          <button class="button button-secondary" :disabled="checkingModel" @click="checkModel">{{ checkingModel ? '正在检查模型...' : '检查模型能力' }}</button>
          <span class="form-hint">此操作会调用模型，可能产生费用；重复检查受限频约束。</span>
          <span v-if="modelCheckMessage" class="form-hint" role="status">{{ modelCheckMessage }}</span>
        </div>
      </div>
    </header>

    <div class="ai-problem-layout">
      <section class="content-panel ai-problem-form">
        <div class="panel-toolbar">
          <div><h2>出题要求</h2><p>描述越具体，生成结果越稳定。</p></div>
          <span class="panel-count">受限自动流程</span>
        </div>
        <div class="requirements">
          <label class="form-field"><span>题目方向</span><textarea v-model="topicHint" rows="5" placeholder="例如：设计一道关于区间操作和前缀结构的中等难度算法题，适合 XCPC 入门训练。" /></label>
          <div class="form-grid-two">
            <label class="form-field"><span>难度</span><select v-model="difficulty"><option value="EASY">简单</option><option value="MEDIUM">中等</option><option value="HARD">困难</option></select></label>
            <label class="form-field"><span>测试用例数量</span><input v-model.number="testCaseCount" type="number" min="8" max="30" /></label>
          </div>
          <fieldset class="form-fieldset"><legend>目标语言</legend><div class="role-options"><button type="button" :class="{ active: targetLanguages.includes('CPP17') }" @click="toggleLanguage('CPP17')"><strong>C++17</strong><span>生成参考和独立程序</span></button><button type="button" :class="{ active: targetLanguages.includes('JAVA21') }" @click="toggleLanguage('JAVA21')"><strong>Java 21</strong><span>进行跨语言核对</span></button></div></fieldset>
          <label class="form-field"><span>补充要求 <small>可选</small></span><textarea v-model="additionalRequirements" rows="4" placeholder="例如：题面说明复杂度，样例至少 2 组，测试覆盖边界和重复元素。" /></label>
          <label class="form-field"><span>随机种子 <small>可选</small></span><input v-model="seed" type="text" placeholder="留空则自动生成" /></label>
          <div v-if="error" class="alert alert-error">{{ error }}</div>
          <p class="muted">任务会先保存；AI 服务繁忙时将等待资源，并保留可查询的进度。</p>
          <button class="button button-primary button-block" :disabled="loading" @click="start">{{ loading ? '正在创建任务...' : '开始自动出题' }}</button>
        </div>
      </section>

      <GenerationTaskList :key="listVersion" :paused="drawerOpen" :disabled="loading"
        @select="openTask" @revoked="revokeAccess" />
    </div>

    <Teleport to="body">
      <dialog ref="drawer" class="task-drawer" aria-labelledby="progress-title" @cancel.prevent="closeDrawer"
        @click.self="closeDrawer">
        <div class="drawer-shell">
          <header class="drawer-header">
            <h2 id="progress-title">阶段进度</h2>
            <span v-if="task" class="drawer-state" :class="task.status">{{ generationStatus[task.status] }}</span>
            <button class="drawer-close" aria-label="关闭阶段进度" autofocus @click="closeDrawer">
              <svg viewBox="0 0 24 24" width="20" height="20" aria-hidden="true"><path d="m6 6 12 12M18 6 6 18" stroke="currentColor" stroke-width="2" stroke-linecap="round"/></svg>
            </button>
          </header>
          <div v-if="drawerOpen" :key="selectedId" class="drawer-body ai-problem-progress">
            <div v-if="detailError" class="alert alert-error" role="alert">
              {{ detailError }}
              <button v-if="!task" class="button button-secondary" @click="openTask(selectedId)">重新加载</button>
            </div>
            <p v-else-if="!task" role="status">正在读取阶段记录…</p>
            <template v-if="task && progress">
              <h3 class="drawer-topic">{{ task.topicHint }}</h3>
              <p role="status">{{ progress.detail }}</p>
              <dl class="generation-meta">
                <div v-if="running"><dt>进度同步</dt><dd>{{ connection }}</dd></div>
                <div v-if="progress.elapsed"><dt>{{ progress.elapsedLabel }}</dt><dd>{{ progress.elapsed }}</dd></div>
                <div v-if="progress.latestCompleted"><dt>最近完成</dt><dd>{{ progress.latestCompleted }}</dd></div>
              </dl>
              <ol class="phase-track" aria-label="出题流程">
                <li v-for="step in progress.steps" :key="step.label" :class="step.state"
                  :aria-current="step.state === 'active' ? 'step' : undefined"
                  :aria-label="step.label + (step.state === 'done' ? '，已完成' : '')">{{ step.label }}</li>
              </ol>
              <GenerationQualityChecks :task="task" :tick="tick" />
              <section v-if="historyRows.length" class="stage-log">
                <h3>阶段记录 · 已完成 {{ completedCount }} 个阶段</h3>
                <ol>
                  <li v-for="row in historyRows" :key="row.sequence" :class="{ rejected: row.hint, active: row.status === '执行中' }">
                    <div><strong>{{ row.label }}</strong><span>第 {{ row.round }} 轮</span><b>{{ row.status }}</b></div>
                    <small>{{ row.time }}<template v-if="row.status !== '执行中' && row.status !== '结果未确认'"> · {{ row.duration }}</template><template v-if="row.targets"> · {{ row.targets }}</template></small>
                    <p v-if="row.hint">{{ row.hint }}</p>
                  </li>
                </ol>
              </section>
              <div v-if="task.status === 'REVIEW_REQUIRED'" class="review-card">
                <div class="panel-toolbar"><div><h3>题目待审核</h3><p>请确认题面和检查摘要，确认后才会对学生公开。</p></div><span class="panel-count">版本 {{ task.currentVersion ?? task.version ?? '当前' }}</span></div>
                <template v-if="task.preview">
                  <h4>{{ task.preview.title }}</h4>
                  <p>{{ task.preview.description || task.preview.statement }}</p>
                  <div v-if="task.preview.samples?.length" class="sample-list"><div v-for="sample in task.preview.samples" :key="sample.index ?? sample.inputData"><strong>样例 {{ sample.index ?? '' }}</strong><pre>{{ sample.inputData }}</pre><pre>{{ sample.outputData }}</pre></div></div>
                </template>
                <button class="button button-primary" :disabled="publishLoading" @click="publish">{{ publishLoading ? '正在发布...' : '确认发布题目' }}</button>
              </div>
              <div v-if="task.status === 'PUBLISHED'" class="alert alert-success">题目已生成并发布：<strong>{{ task.problemKey }}</strong></div>
              <div v-if="task.status === 'FAILED' || task.status === 'UNCERTAIN'" class="alert alert-error">
                {{ aiTaskError(task.errorMessage) || (task.status === 'UNCERTAIN' ? '本次生成结果尚未确认。' : '题目生成失败，未发布不完整题目。') }}
                <p>反馈此问题时，请提供任务编号 <code>{{ task.generationId }}</code>，方便维护人员查询生成记录。</p>
              </div>
              <div v-if="task.stage === 'WAITING_RESOURCE'" class="alert alert-info">AI 服务暂时繁忙，任务已保存，正在等待资源。</div>
              <AiTaskRetry :generation-id="task.generationId" :status="task.status" :execution="task.execution"
                :duplicate-generator="task.errorMessage === 'GENERATOR_DUPLICATE'"
                :review-failure="task.errorMessage?.startsWith('AI:review:')"
                :resume-candidate-count="task.resumeCandidateCount" kind="PROBLEM" @retried="openRetry" />
              <div v-if="task.status === 'EXPIRED'" class="alert alert-error">该待审核题目已过期，请重新发起生成。</div>
              <div v-if="pollingMessage" class="alert alert-warning">{{ pollingMessage }}，系统会自动重试状态查询。</div>
              <dl class="generation-meta"><div><dt>难度</dt><dd>{{ ({ EASY: '简单', MEDIUM: '中等', HARD: '困难' })[task.difficulty] }}</dd></div><div><dt>测试数量</dt><dd>{{ task.requestedTestCount }}</dd></div><div><dt>任务编号</dt><dd class="mono">{{ task.generationId }}</dd></div></dl>
            </template>
          </div>
        </div>
      </dialog>
    </Teleport>
  </div>
</template>

<style scoped>
.requirements { display: grid; gap: 16px; padding: 20px 22px 22px; }
.requirements > * { min-width: 0; margin: 0; }
.requirements .muted { font-size: 13px; line-height: 1.6; }
@media (max-width: 480px) { .requirements { padding: 16px; } }
:global(body:has(.task-drawer[open])) { overflow: hidden; }
.task-drawer { position: fixed; inset: 0 0 0 auto; margin: 0; padding: 0; border: 0; width: min(540px, 100vw); max-width: 100%; max-height: none; height: 100dvh; color: var(--text); background: var(--surface); box-shadow: -12px 0 44px #1018281f; }
.task-drawer::backdrop { background: rgb(16 24 40 / 36%); }
.drawer-shell { height: 100%; display: flex; flex-direction: column; }
.drawer-header { display: flex; align-items: center; gap: 12px; padding: 16px 22px; border-bottom: 1px solid var(--line); }
.drawer-header h2 { font-size: 18px; margin: 0; }
.drawer-state { font-size: 12px; color: var(--primary-dark); padding: 4px 9px; border-radius: 6px; background: var(--primary-soft); }
.drawer-state.PUBLISHED { color: #087653; background: var(--success-soft); }
.drawer-state.UNCERTAIN, .drawer-state.REVIEW_REQUIRED { color: #a55207; background: var(--warning-soft); }
.drawer-state.FAILED { color: var(--danger); background: var(--danger-soft); }
.drawer-close { margin-left: auto; display: grid; place-items: center; width: 36px; height: 36px; background: var(--surface-muted); color: var(--text); border-radius: 8px; }
.drawer-close:hover { color: var(--primary); background: var(--primary-soft); }
.drawer-body { overflow-y: auto; overscroll-behavior: contain; padding: 22px; overflow-wrap: anywhere; flex: 1; }
.drawer-topic { margin: 0 0 8px; font-size: 16px; line-height: 1.6; }
.drawer-body > p { font-size: 13px; color: var(--muted); margin: 0; }
.drawer-body .generation-meta { margin: 14px 0; padding-top: 12px; }
.drawer-body .alert { margin: 12px 0; }
.drawer-body pre { white-space: pre-wrap; }
.phase-track { display: flex; gap: 4px; margin: 20px 0 24px; padding: 0; list-style: none; }
.phase-track li { flex: 1; font-size: 12px; text-align: center; padding-top: 8px; border-top: 4px solid var(--line); color: var(--muted); }
.phase-track .done { border-color: var(--success); }
.phase-track .active { border-color: var(--primary); color: var(--primary-dark); font-weight: 600; }
@media (max-width: 480px) {
  .drawer-body, .drawer-header { padding: 14px; }
  .phase-track li { font-size: 11px; }
}
@media (prefers-reduced-motion: no-preference) {
  .task-drawer[open] { animation: drawer-in .2s ease-out; }
  @keyframes drawer-in { from { transform: translateX(100%); } }
}
.stage-log { margin: 16px 0; font-size: .88rem; }
.stage-log h3 { margin: 0; font-size: 14px; font-weight: 600; }
.stage-log ol { list-style: none; margin: 14px 0 0 6px; padding: 0; }
.stage-log li { position: relative; padding: 0 0 16px 18px; border-left: 1px solid var(--line); }
.stage-log li:last-child { border-color: transparent; padding-bottom: 0; }
.stage-log li::before { content: ''; position: absolute; top: 6px; left: -5px; width: 9px; height: 9px; border-radius: 50%; background: var(--success); }
.stage-log li.rejected::before { background: var(--danger); }
.stage-log li.active::before { background: var(--primary); box-shadow: 0 0 0 4px var(--primary-soft); }
.stage-log li.active b { color: var(--primary); }
.stage-log li div { display: flex; align-items: baseline; gap: 8px; flex-wrap: wrap; }
.stage-log span, .stage-log small { font-size: .78rem; color: var(--muted); font-variant-numeric: tabular-nums; }
.stage-log b { margin-left: auto; font-size: .8rem; color: var(--success); }
.stage-log .rejected b { color: var(--danger); }
.stage-log p { margin: 4px 0 0; line-height: 1.6; }
.model-check { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; margin-top: 12px; }
</style>
