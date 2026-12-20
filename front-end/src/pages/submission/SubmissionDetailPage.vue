<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue';
import { RouterLink, useRoute } from 'vue-router';
import { getSubmission, getSubmissionExecution, retrySubmission } from '../../api/client';
import { useAuthStore } from '../../stores/auth';
import VerdictBadge from '../../components/submission/VerdictBadge.vue';
import StudentCoachPanel from '../../components/coach/StudentCoachPanel.vue';
import type { Submission, SubmissionExecution, SubmissionStatus } from '../../types';

const route = useRoute();
const auth = useAuthStore();
const submission = ref<Submission | null>(null);
const pageSize = 3;
const page = ref(1);
const expandedIndex = ref<number | null>(null);
const evaluated = computed(() => submission.value?.evaluatedCaseCount ?? submission.value?.cases.length ?? 0);
const passed = computed(() => submission.value?.passedCaseCount
  ?? submission.value?.cases.filter(item => item.status === 'ACCEPTED').length ?? 0);
const pageCount = computed(() => Math.ceil((submission.value?.cases.length ?? 0) / pageSize));
const visibleCases = computed(() => auth.isTeacher
  ? submission.value?.cases.slice((page.value - 1) * pageSize, page.value * pageSize) ?? []
  : []);

function changePage(next: number) {
  page.value = next;
  expandedIndex.value = null;
}

function preview(text: string) {
  if (!text) return '（空）';
  const lines = text.slice(0, 500).split('\n');
  const clipped = text.length > 500 || lines.length > 8;
  return lines.slice(0, 8).join('\n') + (clipped ? '\n…（已截断）' : '');
}

const coachLearningEligible = computed(() => submission.value?.status === 'FINISHED' && submission.value.verdict === 'WRONG_ANSWER');
const error = ref('');
const execution = ref<SubmissionExecution | null>(null);
const retryReason = ref('');
const retryBusy = ref(false);
const retryError = ref('');
let pendingRetry: { content: string; requestId: string } | undefined;
let loadVersion = 0;
const terminalStatuses = new Set(['FINISHED', 'FAILED']);
let pollTimer: number | undefined;

/**
 * 返回列表的地址只接受“解析后路径严格为 /submissions”的站内地址。
 * returnTo 来自地址栏，直接塞进 RouterLink 会把 `//evil.com` 这类协议相对地址
 * 变成站外跳转，所以除了前缀判断还要比对解析后的 path。
 */
const returnTo = computed(() => {
  const raw = route.query.returnTo;
  const value = Array.isArray(raw) ? raw[0] : raw;
  if (typeof value !== 'string' || value.length === 0) return '/submissions';
  try {
    const resolved = new URL(value, window.location.origin);
    if (resolved.origin !== window.location.origin) return '/submissions';
    if (resolved.pathname !== '/submissions' && resolved.pathname !== '/submissions/') return '/submissions';
    // 只回传站内相对部分，避免把绝对地址再写回地址栏。
    return `${resolved.pathname}${resolved.search}`;
  } catch {
    return '/submissions';
  }
});

const statusLabels: Record<SubmissionStatus, string> = {
  WAITING_REJUDGE: '等待重测生效',
  WAITING_DISPATCH: '等待派发',
  RETRY_PENDING: '等待重试',
  QUEUED: '排队中',
  COMPILING: '编译中',
  RUNNING: '评测中',
  FINISHED: '已完成',
  FAILED: '评测失败'
};

function stopPolling() {
  if (pollTimer) window.clearTimeout(pollTimer);
  pollTimer = undefined;
}

function formatDate(value: string) {
  return new Date(value).toLocaleString('zh-CN', { hour12: false });
}

function formatCaseTime(timeUs: number | undefined, timeMs: number) {
  if (typeof timeUs !== 'number' || timeUs < 0) return timeMs >= 0 ? `${timeMs} ms` : '-';
  if (timeUs === 0) return '< 1 ms';
  if (timeUs < 1000) return `${timeUs} µs`;
  if (timeUs < 100_000) return `${(timeUs / 1000).toFixed(2)} ms`;
  return `${Math.round(timeUs / 1000)} ms`;
}

function formatMemory(memoryKb: number | undefined) {
  if (typeof memoryKb !== 'number' || memoryKb < 0) return '-';
  if (memoryKb < 1024) return `${memoryKb} KiB`;
  const memoryMb = memoryKb / 1024;
  return `${memoryMb.toFixed(2)} MiB`;
}

async function load(id: string, version = loadVersion) {
  try {
    const [data, progress] = await Promise.all([getSubmission(id), getSubmissionExecution(id)]);
    if (version !== loadVersion) return;
    if (data.evaluationRound !== submission.value?.evaluationRound || data.cases.length < (page.value - 1) * pageSize + 1) {
      changePage(1);
    }
    submission.value = data;
    execution.value = progress;
    error.value = '';
    if (!terminalStatuses.has(data.status)) pollTimer = window.setTimeout(() => void load(id, version), 1000);
  } catch (reason) {
    if (version !== loadVersion) return;
    error.value = reason instanceof Error ? reason.message : '提交记录加载失败';
    pollTimer = window.setTimeout(() => void load(id, version), 2000);
  }
}

async function retryExecution() {
  if (!submission.value || !execution.value?.teacherRetryAllowed || retryBusy.value) return;
  const id = submission.value.submissionId;
  const round = execution.value.evaluationRound;
  const attempt = execution.value.attempt;
  const reason = retryReason.value.trim();
  if (!reason) { retryError.value = '请填写重试原因。'; return; }
  const content = JSON.stringify([id, round, attempt, reason]);
  if (!pendingRetry || pendingRetry.content !== content) pendingRetry = { content, requestId: crypto.randomUUID() };
  retryBusy.value = true;
  retryError.value = '';
  const version = loadVersion;
  try {
    await retrySubmission(id, { expectedRound: round, expectedAttempt: attempt, reason, requestId: pendingRetry.requestId });
    if (version !== loadVersion) return;
    pendingRetry = undefined;
    retryReason.value = '';
    stopPolling();
    await load(String(id), version);
  } catch (failure) {
    if (version === loadVersion) retryError.value = failure instanceof Error ? failure.message : '重试受理失败';
  } finally { if (version === loadVersion) retryBusy.value = false; }
}

watch(() => String(route.params.id ?? ''), (id) => {
  stopPolling();
  loadVersion++;
  submission.value = null;
  changePage(1);
  execution.value = null;
  pendingRetry = undefined;
  retryReason.value = '';
  retryError.value = '';
  retryBusy.value = false;
  error.value = '';
  if (id) void load(id);
}, { immediate: true });

onBeforeUnmount(() => { loadVersion++; stopPolling(); });
</script>

<template>
  <div v-if="!submission" class="loading-state">{{ error || '正在加载提交记录...' }}</div>
  <div v-else class="page-stack submission-detail-page">
    <div class="problem-breadcrumb"><RouterLink to="/">题库</RouterLink><span>/</span><RouterLink :to="`/problems/${submission.problemId}`">{{ submission.problemId }}</RouterLink><span>/</span><span>提交 #{{ submission.submissionId }}</span></div>

    <div class="submission-detail-actions">
      <RouterLink :to="returnTo" class="button button-secondary">← 返回我的提交</RouterLink>
    </div>

    <section class="submission-summary content-panel">
      <div class="submission-title">
        <div><p class="page-kicker">提交记录</p><h1>#{{ submission.submissionId }}</h1></div>
        <VerdictBadge :verdict="submission.verdict" />
      </div>
      <dl class="submission-meta">
        <div><dt>题目</dt><dd><RouterLink :to="`/problems/${submission.problemId}`">{{ submission.problemId }}</RouterLink></dd></div>
        <div><dt>用户</dt><dd>#{{ submission.userId }}</dd></div>
        <div><dt>语言</dt><dd>{{ submission.language }}</dd></div>
        <div><dt>状态</dt><dd>{{ statusLabels[submission.status] }}</dd></div>
        <div><dt>提交时间</dt><dd>{{ formatDate(submission.createdAt) }}</dd></div>
        <div><dt>评测轮次</dt><dd>{{ typeof submission.evaluationRound === 'number' ? submission.evaluationRound + 1 : '未记录' }}</dd></div>
        <div><dt>评测版本</dt><dd><code v-if="submission.evaluationBasis === 'FIXED' && submission.evaluationVersion" :title="submission.evaluationVersion">{{ submission.evaluationVersion.slice(0, 12) }}</code><span v-else>未留存固定评测依据</span></dd></div>
      </dl>
    </section>

    <section v-if="execution && (execution.state === 'RETRY_WAIT' || execution.state === 'EXHAUSTED')" class="content-panel">
      <h2>{{ execution.state === 'EXHAUSTED' ? '自动重试已耗尽' : '等待自动重试' }}</h2>
      <p>本轮已执行 {{ execution.cycleAttempts }} 次，最多 {{ execution.maxAttempts }} 次。评测仍使用提交时保存的版本。</p>
      <p v-if="execution.failureCode">{{ execution.failureCode === 'LEASE_EXPIRED' ? '评测工作者中断。' : '评测执行服务暂不可用或返回了不完整的结果。' }}</p>
      <p v-if="execution.retryAfterMs !== null">约 {{ Math.ceil(execution.retryAfterMs / 1000) }} 秒后重试</p>
      <p v-if="execution.state === 'RETRY_WAIT'">无需重复提交，服务恢复后会继续评测。</p>
      <p v-else-if="!execution.teacherRetryAllowed">请联系教师检查执行服务并重试。</p>
      <form v-if="execution.teacherRetryAllowed" @submit.prevent="retryExecution">
        <label for="execution-retry-reason">重试原因</label>
        <input id="execution-retry-reason" v-model="retryReason" maxlength="200" required :disabled="retryBusy" />
        <button class="button button-primary" :disabled="retryBusy">{{ retryBusy ? '正在受理...' : '重试本轮评测' }}</button>
        <p v-if="retryError" role="alert">{{ retryError }}</p>
      </form>
    </section>
    <p v-if="error" role="alert">{{ error }}，正在重试查询。</p>

    <section v-if="submission.compileOutput" class="output-section content-panel"><div class="panel-toolbar panel-toolbar-compact"><div><h2>编译信息</h2><p>编译器返回的诊断信息</p></div></div><pre>{{ submission.compileOutput }}</pre></section>
    <section v-if="auth.isTeacher && submission.runtimeMessage" class="output-section content-panel"><div class="panel-toolbar panel-toolbar-compact"><div><h2>运行信息</h2><p>评测服务返回的运行说明</p></div></div><pre>{{ preview(submission.runtimeMessage) }}</pre></section>

    <StudentCoachPanel v-if="auth.user?.role === 'STUDENT' && auth.user.userId === submission.userId"
      :key="`${submission.submissionId}:${coachLearningEligible}`" :submission-id="submission.submissionId" :learning-eligible="coachLearningEligible" />
    <section class="content-panel cases-section">
      <div class="panel-toolbar panel-toolbar-compact">
        <h2>测试点结果</h2>
        <span v-if="evaluated" class="panel-count">已通过 {{ passed }} / {{ evaluated }}</span>
      </div>
      <p v-if="!evaluated && submission.status === 'FINISHED'" class="empty-state">本次提交没有测试点结果</p>
      <div v-else-if="!evaluated" class="empty-state"><strong>{{ submission.status === 'WAITING_REJUDGE' ? '提交已保存，等待重测生效' : submission.status === 'WAITING_DISPATCH' ? '提交已保存，等待派发' : submission.status === 'FAILED' ? '本轮评测未完成' : submission.status === 'RETRY_PENDING' ? '等待恢复评测' : '评测正在准备中' }}</strong><span v-if="!terminalStatuses.has(submission.status)">页面会自动刷新，无需重复提交。</span></div>
      <div v-else-if="auth.isTeacher" class="case-list">
        <article v-for="item in visibleCases" :key="item.index" class="case-card">
          <button type="button" class="case-summary" :aria-expanded="expandedIndex === item.index"
            @click="expandedIndex = expandedIndex === item.index ? null : item.index">
            <strong>测试点 #{{ item.index }}</strong>
            <VerdictBadge :verdict="item.status" />
            <span>{{ expandedIndex === item.index ? '收起' : '查看详情' }}</span>
          </button>
          <div v-if="expandedIndex === item.index" class="case-detail">
            <div class="case-raw-metrics">
              <span v-if="item.sample" class="sample-tag">样例</span>
              <span>耗时 {{ formatCaseTime(item.timeUs, item.timeMs) }}</span>
              <span>内存 {{ formatMemory(item.memoryKb) }}</span>
              <template v-if="typeof item.cpuTimeUs === 'number'">
                <span>原始 CPU {{ formatCaseTime(item.cpuTimeUs, -1) }}</span>
                <span>Wall {{ formatCaseTime(item.wallTimeUs, -1) }}</span>
                <span>原始内存 {{ formatMemory(item.rawMemoryKb) }}</span>
                <span v-if="item.metricsVersion?.startsWith('runtime-baseline-') && typeof item.memoryBaselineKb === 'number'">运行时基线 {{ formatMemory(item.memoryBaselineKb) }}</span>
              </template>
            </div>
            <p v-if="item.message" class="case-message">{{ preview(item.message) }}</p>
            <div v-if="!item.outputHidden" class="diff-grid">
              <div><span>期望输出</span><pre>{{ preview(item.expectedOutput) }}</pre></div>
              <div><span>实际输出</span><pre>{{ preview(item.actualOutput) }}</pre></div>
            </div>
          </div>
        </article>
        <nav v-if="pageCount > 1" class="case-pages" aria-label="测试点分页">
          <button type="button" class="button button-secondary" :disabled="page === 1" @click="changePage(page - 1)">上一页</button>
          <span>{{ page }} / {{ pageCount }}</span>
          <button type="button" class="button button-secondary" :disabled="page >= pageCount" @click="changePage(page + 1)">下一页</button>
        </nav>
      </div>
    </section>
  </div>
</template>

<style scoped>
.submission-detail-actions {
  display: flex;
}
.case-summary {
  width: 100%;
  grid-template-columns: 1fr auto auto;
  text-align: left;
  border: 0;
  background: transparent;
  cursor: pointer;
}
.case-summary:hover, .case-summary[aria-expanded="true"] { background: var(--surface-soft); }
.case-pages, .case-raw-metrics { display: flex; flex-wrap: wrap; align-items: center; gap: 12px; }
.case-pages { justify-content: center; font-size: .8rem; }
.case-raw-metrics { padding: 12px 14px; font-size: .8rem; }
.case-detail pre, .case-message { max-height: 12em; overflow: auto; overflow-wrap: anywhere; }
</style>
