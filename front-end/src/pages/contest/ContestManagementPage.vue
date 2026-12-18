<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';
import { RouterLink } from 'vue-router';
import { createContestCommandSender, errorMessage, listManagedContests, updateContest } from '../../api/client';
import { contestOperationMessage, contestOperationPending } from '../../utils/contestOperations';
import type { ContestAdmin, ContestPhase, ContestScoringMode, ContestStatus } from '../../types';
import type { UpdateContestPublicationRequest } from '../../types';

const contests = ref<ContestAdmin[]>([]);
const loading = ref(true);
const mutating = ref(false);
const error = ref('');
const message = ref('');
const sendCommand = createContestCommandSender();
let pollTimer: ReturnType<typeof setTimeout> | undefined;
let disposed = false;
const releaseIntents = new Map<string, string>();

const phaseLabels: Record<ContestPhase, string> = {
  UPCOMING: '未开始',
  RUNNING: '进行中',
  ENDED: '已结束',
  CANCELLED: '已取消'
};
const statusLabels: Record<ContestStatus, string> = {
  DRAFT: '草稿',
  PUBLISHED: '已发布',
  CANCELLED: '已取消'
};

const publishedCount = computed(() => contests.value.filter((contest) => contest.status === 'PUBLISHED').length);
const draftCount = computed(() => contests.value.filter((contest) => contest.status === 'DRAFT').length);

function phaseLabel(phase: ContestPhase) {
  return phaseLabels[phase] ?? phase;
}

function statusLabel(status: ContestStatus) {
  return statusLabels[status] ?? status;
}

function scoringModeLabel(mode: ContestScoringMode) {
  return mode === 'ICPC' ? 'ICPC' : 'IOI';
}

function formatDate(value: string) {
  return value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '-';
}

async function load(background = false) {
  clearTimeout(pollTimer);
  if (!background) loading.value = true;
  error.value = '';
  try {
    contests.value = await listManagedContests();
  } catch (reason) {
    error.value = errorMessage(reason, '竞赛列表加载失败');
  } finally {
    loading.value = false;
    if (!disposed && contests.value.some((contest) => contestOperationPending(contest.operation))) {
      pollTimer = setTimeout(() => void load(true), 1500);
    }
  }
}

async function publish(contest: ContestAdmin) {
  if (mutating.value || contestOperationPending(contest.operation)) return;
  if (!window.confirm(`确定发布竞赛“${contest.title}”吗？发布后赛制与赛题编排将被冻结。`)) return;
  mutating.value = true;
  error.value = '';
  message.value = '';
  try {
    const result = await sendCommand('publish', contest.contestId);
    message.value = contestOperationMessage(result.operation);
    await load();
  } catch (reason) {
    error.value = errorMessage(reason, '发布竞赛失败');
  } finally {
    mutating.value = false;
  }
}

/** 竞赛级题目公开开关：可写可逆，取消的竞赛也可切换。 */
async function toggleProblemsPublic(contest: ContestAdmin) {
  if (mutating.value || contestOperationPending(contest.operation)) return;
  const nextValue = !contest.problemsPublic;
  const prompt = nextValue
    ? `确定把竞赛“${contest.title}”的赛题公开回题库吗？`
    : `确定重新隐藏竞赛“${contest.title}”的赛题吗？`;
  if (!window.confirm(prompt)) return;
  mutating.value = true;
  error.value = '';
  message.value = '';
  try {
    const intent = `${contest.contestId}:${nextValue}`;
    const key = releaseIntents.get(intent) ?? crypto.randomUUID();
    releaseIntents.set(intent, key);
    const payload: UpdateContestPublicationRequest = { problemsPublic: nextValue, operationId: key };
    const result = await updateContest(contest.contestId, payload);
    releaseIntents.delete(intent);
    message.value = contestOperationMessage(result.operation);
    await load();
  } catch (reason) {
    error.value = errorMessage(reason, '赛题公开状态更新失败');
  } finally {
    mutating.value = false;
  }
}

async function cancel(contest: ContestAdmin) {
  if (mutating.value || contestOperationPending(contest.operation)) return;
  if (!window.confirm(`确定取消竞赛“${contest.title}”吗？取消后参赛者将无法继续答题。`)) return;
  mutating.value = true;
  error.value = '';
  message.value = '';
  try {
    const result = await sendCommand('cancel', contest.contestId);
    message.value = contestOperationMessage(result.operation);
    await load();
  } catch (reason) {
    error.value = errorMessage(reason, '取消竞赛失败');
  } finally {
    mutating.value = false;
  }
}

onMounted(() => void load());
onBeforeUnmount(() => { disposed = true; clearTimeout(pollTimer); });
</script>

<template>
  <div class="page-stack management-page">
    <header class="admin-page-header">
      <div>
        <p class="page-kicker">管理后台</p>
        <h1>竞赛管理</h1>
        <p class="page-subtitle">创建竞赛、编排赛题并发布报名与榜单。</p>
      </div>
      <div class="header-actions-inline">
        <RouterLink to="/admin/problems" class="button button-secondary">返回题库管理</RouterLink>
        <RouterLink to="/admin/contests/new" class="button button-primary">新建竞赛</RouterLink>
      </div>
    </header>

    <div class="admin-stats">
      <div><strong>{{ contests.length }}</strong><span>全部竞赛</span></div>
      <div><strong>{{ publishedCount }}</strong><span>已发布</span></div>
      <div><strong>{{ draftCount }}</strong><span>草稿</span></div>
    </div>

    <div v-if="error" class="alert alert-error">{{ error }}</div>
    <div v-if="message" class="alert alert-success">{{ message }}</div>

    <section class="content-panel">
      <div class="panel-toolbar">
        <div><h2>全部竞赛</h2><p>共 {{ contests.length }} 场竞赛，包含草稿与已取消场次。</p></div>
        <button type="button" class="button button-secondary" :disabled="loading" @click="load()">{{ loading ? '刷新中...' : '刷新' }}</button>
      </div>

      <div v-if="loading" class="table-loading">正在加载竞赛...</div>
      <div v-else-if="contests.length === 0" class="empty-state">
        <strong>还没有竞赛</strong>
        <span>点击“新建竞赛”开始编排第一场比赛。</span>
      </div>
      <div v-else class="oj-table-wrap">
        <div class="contest-management-table">
          <div class="contest-management-row contest-management-head">
            <span>状态</span>
            <span>竞赛</span>
            <span>赛制</span>
            <span>竞赛时间</span>
            <span>报名人数</span>
            <span>题目数</span>
            <span>操作</span>
          </div>
          <div v-for="contest in contests" :key="contest.contestId" class="contest-management-row">
            <span :class="['contest-status', `contest-status-${contest.status.toLowerCase()}`]">{{ statusLabel(contest.status) }}</span>
            <div class="contest-management-title">
              <strong>{{ contest.title }}</strong>
              <span class="muted">{{ phaseLabel(contest.phase) }}</span>
              <span v-if="contest.operation" :class="contest.operation.state === 'FAILED' ? 'text-danger' : 'muted'" role="status">{{ contestOperationMessage(contest.operation) }}</span>
            </div>
            <span>{{ scoringModeLabel(contest.scoringMode) }}</span>
            <span>{{ formatDate(contest.startAt) }} ~ {{ formatDate(contest.endAt) }}</span>
            <span>{{ contest.registrationCount }}</span>
            <span>{{ contest.problems.length }}</span>
            <div class="row-actions">
              <RouterLink :to="`/admin/contests/${contest.contestId}/edit`" class="text-button">编辑</RouterLink>
              <button v-if="contest.status === 'DRAFT'" type="button" class="text-button" :disabled="mutating || contestOperationPending(contest.operation)" @click="publish(contest)">发布</button>
              <button v-if="contest.status === 'PUBLISHED' && contest.phase === 'UPCOMING'" type="button" class="text-button text-danger" :disabled="mutating || contestOperationPending(contest.operation)" @click="cancel(contest)">取消</button>
              <button v-if="contest.status === 'PUBLISHED' || contest.status === 'CANCELLED'" type="button" class="text-button" :disabled="mutating || contestOperationPending(contest.operation)" @click="toggleProblemsPublic(contest)">{{ contest.problemsPublic ? '重新隐藏赛题' : '公开赛题' }}</button>
              <RouterLink v-if="contest.status === 'PUBLISHED'" :to="`/contests/${contest.contestId}/leaderboard?scope=admin`" class="text-button">查看榜单</RouterLink>
            </div>
          </div>
        </div>
      </div>
    </section>
  </div>
</template>
