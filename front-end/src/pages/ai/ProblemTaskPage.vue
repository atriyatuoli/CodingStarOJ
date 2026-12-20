<script setup lang="ts">
import { useRoute, useRouter } from 'vue-router';
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue';
import { ApiError, getProblemReview, openGenerationEvents } from '../../api/client';
import type { AiProblemGeneration, AiProblemStage } from '../../types';
import { completedStages, generationStatus, problemGenerationProgress, referenceFailure, stageHistory, stopStates } from '../../utils/problemGenerationProgress';
import { aiTaskError } from '../../utils/aiTaskError';
import AiTaskRetry from '../../components/ai/AiTaskRetry.vue';
import GenerationQualityChecks from '../../components/ai/GenerationQualityChecks.vue';
import ProblemReviewPage from './ProblemReviewPage.vue';

const props = defineProps<{ id: string }>();
const router = useRouter();
const route = useRoute();
const inspecting = computed(() => route.query.inspect === '1');
const drawer = ref<HTMLDialogElement>();
const task = ref<AiProblemGeneration | null>(null);
const waitingForReview = computed(() => task.value?.status === 'DRAFT_REVIEW' || task.value?.status === 'REVIEW_REQUIRED');

async function showReview() {
  drawer.value?.close();
  if (task.value?.status === 'DRAFT_REVIEW' && !inspecting.value) {
    await router.replace({ query: { ...route.query, inspect: '1' } });
  }
  document.querySelector<HTMLElement>('.task-detail .review-head')?.scrollIntoView({ block: 'nearest' });
}
const detailError = ref('');
const pollingMessage = ref('');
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
const historyRows = computed(() => stageHistory(task.value?.stages ?? [], !running.value, task.value?.referenceLanguages ?? task.value?.targetLanguages));
const completedCount = computed(() => completedStages(task.value?.stages));
const referenceError = computed(() => referenceFailure(task.value?.errorMessage));
const progress = computed(() => task.value && problemGenerationProgress(task.value, {
  now: Date.now(),
  snapshotAge: tick.value - receivedAt,
  pageAge: tick.value - openedAt,
}));

function stopPolling() {
  pollingVersion++;
  stream?.close();
  stream = undefined;
  connection.value = '';
  if (timer !== undefined) window.clearTimeout(timer);
  timer = undefined;
}

function nextPollDelay() {
  return Math.min(8000, 1600 * Math.max(1, pollFailures));
}


function revokeAccess() {
  stopPolling();
  drawer.value?.close();
  task.value = null;
  detailError.value = '会话已失效或没有查看权限，请重新登录后查看任务。';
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
      const next = await getProblemReview(id);
      if (!current()) return;
      task.value = next;
      if (next.status === 'REVIEW_REQUIRED' || next.status === 'DRAFT_REVIEW') drawer.value?.close();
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

async function openTask(id: string, showProgress = false) {
  stopPolling();
  drawer.value?.close();
  const version = pollingVersion;
  task.value = null;
  pollingMessage.value = '';
  detailError.value = '';
  try {
    const next = await getProblemReview(id);
    if (version !== pollingVersion) return;
    task.value = next;
    observe(id);
    if (showProgress) {
      await nextTick();
      if (task.value?.generationId === id && !inspecting.value && !drawer.value?.open) {
        drawer.value?.showModal();
      }
    }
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


function openRetry(id: string) {
  void router.push({ name: 'ai-problem-review', params: { id } });
}
watch(() => props.id, id => openTask(id, true), { immediate: true });
onBeforeUnmount(stopPolling);
</script>

<template>
  <div class="page-stack task-detail">
    <header class="task-actions">
      <RouterLink class="back-link" :to="{ name: 'ai-problem-generation' }">← 返回出题任务</RouterLink>
      <template v-if="task">
        <button class="button button-secondary" aria-haspopup="dialog" @click="drawer?.showModal()">任务进度 · 阶段记录</button>
        <span class="drawer-state" :class="task.status">{{ generationStatus[task.status] }}</span>
        <button v-if="task.status === 'DRAFT_REVIEW' && !inspecting && task.preview" class="button button-primary" @click="showReview">查看并初审</button>
      </template>
    </header>
    <div v-if="detailError" class="alert alert-error" role="alert">
      {{ detailError }} <button class="button button-secondary" @click="openTask(id)">重新加载</button>
    </div>
    <p v-else-if="!task" role="status">正在读取任务…</p>
    <template v-if="task && progress">
      <div v-if="waitingForReview && !task.preview" class="alert alert-error" role="alert">
        暂时无法读取审核内容。请重新加载当前任务，无需重新生成。
        <button class="button button-secondary" @click="openTask(id)">重新加载</button>
      </div>
      <ProblemReviewPage :key="task.generationId" :task="task" :inspecting="inspecting" @refresh="openTask(id)" />
      <Teleport to="body">
        <dialog id="task-progress" ref="drawer" class="task-drawer" aria-labelledby="progress-title" @click.self="drawer?.close()">
          <button type="button" class="edge-toggle collapse-progress" title="收起任务进度" aria-label="收起任务进度" @click="drawer?.close()">
            <svg aria-hidden="true" viewBox="0 0 24 24"><path d="m9 5 7 7-7 7" /></svg>
          </button>
          <div class="drawer-shell">
            <header class="drawer-header">
              <h2 id="progress-title">阶段记录</h2>
              <button class="drawer-close" aria-label="关闭阶段记录" autofocus @click="drawer?.close()">×</button>
            </header>
            <div class="drawer-body ai-problem-progress">
              <h3 class="drawer-topic">{{ task.topicHint }}</h3>
              <p role="status">{{ progress.detail }}</p>
              <div v-if="waitingForReview" class="review-action">
                <button v-if="task.preview" class="button button-primary" @click="showReview">
                  {{ task.status === 'DRAFT_REVIEW' ? '查看并初审' : '进入教师终审' }}
                </button>
                <button v-else class="button button-secondary" @click="openTask(id)">重新加载审核内容</button>
                <small v-if="task.preview">{{ task.status === 'DRAFT_REVIEW' ? '查看题面、公开样例和标程。确认通过后才生成正式数据。' : '核对题目与测试数据。确认发布后学生才可查看。' }}</small>
              </div>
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
              <GenerationQualityChecks v-if="task.status !== 'DRAFT_REVIEW'" :task="task" :tick="tick" />
              <div v-if="task.status === 'PUBLISHED'" class="alert alert-success">题目已生成并发布：<strong>{{ task.problemKey }}</strong></div>
              <div v-if="task.status === 'FAILED' || task.status === 'UNCERTAIN'" class="alert alert-error">
                <template v-if="referenceError">
                  <strong>{{ referenceError.summary }}</strong>
                  <p>{{ referenceError.advice }}题目未发布。</p>
                </template>
                <template v-else>{{ aiTaskError(task.errorMessage) || (task.status === 'UNCERTAIN' ? '本次生成结果尚未确认。' : '题目生成失败，未发布不完整题目。') }}</template>
                <p>反馈此问题时，请提供任务编号 <code>{{ task.generationId }}</code>，方便维护人员查询生成记录。</p>
              </div>
              <div v-if="task.stage === 'WAITING_RESOURCE'" class="alert alert-info">AI 服务暂时繁忙，任务已保存，正在等待资源。</div>
              <AiTaskRetry :generation-id="task.generationId" :status="task.status" :execution="task.execution"
                :retryable="task.retryable"
                :retry-from-tests="task.retryFromTests"
                :duplicate-generator="task.errorMessage === 'GENERATOR_DUPLICATE'"
                :invalid-generator="task.errorMessage === 'GENERATOR_INVALID'"
                :review-failure="task.errorMessage?.startsWith('AI:review:')"
                :resume-candidate-count="task.resumeCandidateCount" kind="PROBLEM" @retried="openRetry" />
              <div v-if="task.status === 'EXPIRED'" class="alert alert-error">该待审核题目已过期，请重新发起生成。</div>
              <div v-if="pollingMessage" class="alert alert-warning">{{ pollingMessage }}，系统会自动重试状态查询。</div>
              <dl class="generation-meta"><div><dt>难度</dt><dd>{{ ({ EASY: '简单', MEDIUM: '中等', HARD: '困难' })[task.difficulty] }}</dd></div><div><dt>测试数量</dt><dd>{{ task.requestedTestCount }}</dd></div><div><dt>任务编号</dt><dd class="mono">{{ task.generationId }}</dd></div></dl>
              <p v-if="!historyRows.length">暂无阶段记录</p>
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

            </div>
          </div>
        </dialog>
        <button type="button" class="edge-toggle expand-progress" title="展开任务进度" aria-label="展开任务进度"
          aria-controls="task-progress" aria-haspopup="dialog" @click="drawer?.showModal()">
          <svg aria-hidden="true" viewBox="0 0 24 24"><path d="m15 5-7 7 7 7" /></svg>
        </button>
      </Teleport>
    </template>
  </div>
</template>
<style scoped>
.task-actions { display:flex; align-items:center; flex-wrap:wrap; gap:12px; }
.task-actions a { margin-right:auto; }
.task-actions button[aria-haspopup] { order:1; }
.task-detail { min-height:calc(100dvh - 130px); align-content:start; }
:global(body:has(.task-drawer[open])) { overflow: hidden; }
.task-drawer { position: fixed; inset: 0 0 0 auto; margin: 0; padding: 0; border: 0; width: min(580px, calc(100vw - 32px)); max-width: 100%; max-height: none; height: 100dvh; overflow: visible; color: var(--text); background: var(--surface); box-shadow: -12px 0 44px #1018281f; }
.edge-toggle {
  top: 50%; transform: translateY(-50%); display: grid; place-items: center;
  width: 32px; height: 56px; padding: 0; border: 1px solid var(--line); border-right: 0;
  border-radius: 12px 0 0 12px; background: var(--surface); color: var(--primary);
  box-shadow: -3px 2px 12px #1018281a; cursor: pointer;
}
.edge-toggle svg { width: 21px; fill: none; stroke: currentColor; stroke-width: 2.4; stroke-linecap: round; stroke-linejoin: round; }
.edge-toggle:hover, .edge-toggle:focus-visible { background: var(--primary-soft); color: var(--primary-dark); }
.expand-progress { position: fixed; right: 0; z-index: 20; }
.collapse-progress { position: absolute; right: 100%; }
.task-drawer[open] + .expand-progress { display: none; }
.task-drawer::backdrop { background: rgb(16 24 40 / 36%); }
.drawer-shell { height: 100%; display: flex; flex-direction: column; }
.drawer-header { display: flex; align-items: center; gap: 12px; padding: 16px 22px; border-bottom: 1px solid var(--line); }
.drawer-header h2 { font-size: 18px; margin: 0; }
.drawer-state { font-size: 12px; color: var(--primary-dark); padding: 4px 9px; border-radius: 6px; background: var(--primary-soft); }
.drawer-state.PUBLISHED { color: #087653; background: var(--success-soft); }
.drawer-state.UNCERTAIN, .drawer-state.REVIEW_REQUIRED, .drawer-state.DRAFT_REVIEW { color: #a55207; background: var(--warning-soft); }
.drawer-state.FAILED { color: var(--danger); background: var(--danger-soft); }
.drawer-close { margin-left: auto; display: grid; place-items: center; width: 36px; height: 36px; background: var(--surface-muted); color: var(--text); border-radius: 8px; }
.drawer-close:hover { color: var(--primary); background: var(--primary-soft); }
.drawer-body { overflow-y: auto; overscroll-behavior: contain; padding: 22px; overflow-wrap: anywhere; flex: 1; }
.drawer-topic { margin: 0 0 8px; font-size: 16px; line-height: 1.6; }
.drawer-body > p { font-size: 13px; color: var(--muted); margin: 0; }
.review-action { display:grid; gap:8px; margin:16px 0; padding:14px; border-radius:10px; background:var(--primary-soft); }
.review-action small { color:var(--text); line-height:1.6; }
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
</style>
