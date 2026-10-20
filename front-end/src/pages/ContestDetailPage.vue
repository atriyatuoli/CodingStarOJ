<script setup lang="ts">
import { computed, defineAsyncComponent, ref, watch } from 'vue';
import { RouterLink, useRoute, useRouter } from 'vue-router';
import { errorMessage, getContest, registerForContest } from '../api/client';
import { useAuth } from '../stores/auth';
import type { ContestDetail, ContestPhase, ContestScoringMode, ContestProblem } from '../types';

const StatementRenderer = defineAsyncComponent(() => import('../statement/StatementRenderer.vue'));

const route = useRoute();
const router = useRouter();
const auth = useAuth();
const contest = ref<ContestDetail | null>(null);
const loading = ref(true);
const error = ref('');
const message = ref('');
const registering = ref(false);
const contestId = computed(() => String(route.params.contestId ?? ''));
const cancelled = computed(() => contest.value?.phase === 'CANCELLED');
const teacherPreview = computed(() => auth.isTeacher.value);
let requestSequence = 0;

const phaseLabels: Record<ContestPhase, string> = {
  UPCOMING: '未开始',
  RUNNING: '进行中',
  ENDED: '已结束',
  CANCELLED: '已取消'
};

const sortedProblems = computed(() => {
  const current = contest.value;
  if (!current || current.problemsHidden) return [];
  return [...current.problems].sort((left, right) => left.orderIndex - right.orderIndex);
});

/** 与后端可见性保持一致：报名参赛者与教师都可以进入赛题。 */
const canEnterProblem = computed(() => {
  const current = contest.value;
  if (!current) return false;
  if (auth.isTeacher.value) return current.phase !== 'CANCELLED';
  return (current.phase === 'RUNNING' || current.phase === 'ENDED') && current.registered;
});

/** 与后端一致：赛前与已取消的竞赛不开放榜单，直接隐藏入口而不是点进去报错。 */
const leaderboardVisible = computed(() => {
  const phase = contest.value?.phase;
  return phase === 'RUNNING' || phase === 'ENDED';
});

const problemPlaceholder = computed(() => (cancelled.value ? '已取消，题集不公开' : '题目将在开赛时公布'));

const registrationClosedHint = computed(() => {
  const current = contest.value;
  if (!current) return '报名';
  if (current.phase === 'CANCELLED') return '竞赛已取消';
  if (current.phase === 'ENDED') return '报名已结束';
  return new Date(current.registrationStartAt) > new Date() ? '报名未开始' : '报名已结束';
});

function phaseLabel(phase: ContestPhase) {
  return phaseLabels[phase] ?? phase;
}

function scoringModeLabel(mode: ContestScoringMode) {
  return mode === 'ICPC' ? 'ICPC' : 'IOI';
}

function formatDate(value: string) {
  return value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '-';
}

function problemIndex(index: number) {
  return String.fromCharCode(65 + index);
}

function problemLink(problem: ContestProblem) {
  return `/contests/${contestId.value}/problems/${encodeURIComponent(problem.problemKey)}?contestId=${contestId.value}`;
}


async function load() {
  const requestId = ++requestSequence;
  loading.value = true;
  error.value = '';
  message.value = '';
  try {
    const data = await getContest(contestId.value);
    if (requestId !== requestSequence) return;
    contest.value = data;
  } catch (reason) {
    if (requestId !== requestSequence) return;
    error.value = errorMessage(reason, '竞赛详情加载失败');
    contest.value = null;
  } finally {
    if (requestId === requestSequence) loading.value = false;
  }
}

async function register() {
  const current = contest.value;
  if (!current || registering.value) return;
  if (!auth.isAuthenticated.value) {
    await router.push({ path: '/login', query: { redirect: route.fullPath } });
    return;
  }
  if (!current.registrationOpen || current.registered) return;
  registering.value = true;
  error.value = '';
  message.value = '';
  try {
    await registerForContest(current.contestId);
    message.value = '报名成功，祝你比赛顺利！';
    await load();
  } catch (reason) {
    error.value = errorMessage(reason, '报名失败，请稍后重试');
  } finally {
    registering.value = false;
  }
}

watch(contestId, () => void load(), { immediate: true });
</script>

<template>
  <div v-if="loading" class="loading-state">正在加载竞赛详情...</div>
  <div v-else-if="!contest" class="page-stack">
    <div class="alert alert-error">{{ error || '竞赛不存在或已下架' }}</div>
    <RouterLink to="/contests" class="button button-secondary">返回竞赛列表</RouterLink>
  </div>
  <div v-else class="page-stack">
    <div class="problem-breadcrumb"><RouterLink to="/contests">竞赛</RouterLink><span>/</span><span>{{ contest.title }}</span></div>

    <div v-if="error" class="alert alert-error">{{ error }}</div>
    <div v-if="message" class="alert alert-success">{{ message }}</div>

    <section class="content-panel contest-detail-header">
      <div class="contest-detail-title">
        <div>
          <p class="page-kicker">竞赛 #{{ contest.contestId }}</p>
          <h1>{{ contest.title }}</h1>
          <div class="contest-card-meta">
            <span :class="['contest-badge', `contest-mode-${contest.scoringMode.toLowerCase()}`]">{{ scoringModeLabel(contest.scoringMode) }}</span>
            <span :class="['contest-phase', `contest-phase-${contest.phase.toLowerCase()}`]">{{ phaseLabel(contest.phase) }}</span>
            <span v-if="contest.registered" class="contest-registration registered">已报名</span>
          </div>
        </div>
        <div class="header-actions-inline">
          <RouterLink to="/contests" class="button button-secondary">返回竞赛列表</RouterLink>
          <RouterLink v-if="leaderboardVisible" :to="`/contests/${contest.contestId}/leaderboard`" class="button button-secondary">查看榜单</RouterLink>
          <button
            v-if="!contest.registered && contest.registrationOpen"
            type="button"
            class="button button-primary"
            :disabled="registering"
            @click="register"
          >
            {{ registering ? '报名中...' : (auth.isAuthenticated.value ? '报名' : '登录后报名') }}
          </button>
          <button v-else-if="contest.registered" type="button" class="button button-secondary" disabled>已报名</button>
          <button v-else type="button" class="button button-secondary" disabled>{{ registrationClosedHint }}</button>
        </div>
      </div>

      <dl class="contest-detail-meta">
        <div><dt>竞赛时间</dt><dd>{{ formatDate(contest.startAt) }} ~ {{ formatDate(contest.endAt) }}</dd></div>
        <div><dt>报名窗口</dt><dd>{{ formatDate(contest.registrationStartAt) }} ~ {{ formatDate(contest.registrationEndAt) }}</dd></div>
      </dl>

      <div v-if="contest.description" class="contest-detail-description">
        <StatementRenderer :source="contest.description" format="MARKDOWN" compact />
      </div>
      <p v-else class="muted">本场竞赛暂无额外说明。</p>
    </section>

    <section class="content-panel">
      <div class="panel-toolbar">
        <div><h2>竞赛赛题</h2><p v-if="contest.problemsHidden">{{ problemPlaceholder }}</p></div>
      </div>

      <div v-if="contest.problemsHidden" class="empty-state">
        <strong>{{ problemPlaceholder }}</strong>
        <span v-if="cancelled">如需查看赛题，请联系赛事负责人。</span>
        <span v-else-if="teacherPreview">你可以随时进入赛题试做，用于赛前验证。</span>
        <span v-else>请先完成报名，开赛后即可进入答题。</span>
      </div>
      <div v-else-if="sortedProblems.length === 0" class="empty-state">
        <strong>暂无赛题</strong>
        <span>教师尚未编排本场竞赛的题目。</span>
      </div>
      <div v-else class="contest-problem-list">
        <template v-for="(problem, index) in sortedProblems" :key="problem.problemKey">
          <RouterLink v-if="canEnterProblem" class="contest-problem-item" :to="problemLink(problem)">
            <span class="contest-problem-index">{{ problemIndex(index) }}</span>
            <strong>{{ problem.title }}</strong>
            <span v-if="contest.scoringMode === 'IOI'" class="contest-problem-score">{{ problem.score }} 分</span>
            <span v-else class="contest-problem-score muted">ICPC</span>
            <span class="row-arrow" aria-hidden="true">→</span>
          </RouterLink>
          <div v-else class="contest-problem-item disabled">
            <span class="contest-problem-index">{{ problemIndex(index) }}</span>
            <strong>{{ problem.title }}</strong>
            <span v-if="contest.scoringMode === 'IOI'" class="contest-problem-score">{{ problem.score }} 分</span>
            <span v-else class="contest-problem-score muted">ICPC</span>
            <span class="contest-problem-lock">{{ cancelled ? '题集不公开' : '开赛后开放' }}</span>
          </div>
        </template>
      </div>
    </section>
  </div>
</template>
