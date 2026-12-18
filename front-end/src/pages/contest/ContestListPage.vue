<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { RouterLink } from 'vue-router';
import { listContests } from '../../api/client';
import { useAuthStore } from '../../stores/auth';
import type { ContestPhase, ContestScoringMode, ContestSummary } from '../../types';

const auth = useAuthStore();
const contests = ref<ContestSummary[]>([]);
const loading = ref(true);
const error = ref('');

const phaseLabels: Record<ContestPhase, string> = {
  UPCOMING: '未开始',
  RUNNING: '进行中',
  ENDED: '已结束',
  CANCELLED: '已取消'
};

const runningCount = computed(() => contests.value.filter((contest) => contest.phase === 'RUNNING').length);

function phaseLabel(phase: ContestPhase) {
  return phaseLabels[phase] ?? phase;
}

function scoringModeLabel(mode: ContestScoringMode) {
  return mode === 'ICPC' ? 'ICPC' : 'IOI';
}

function formatDate(value: string) {
  return value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '-';
}

function registrationLabel(contest: ContestSummary) {
  if (contest.registered) return '已报名';
  if (contest.phase === 'CANCELLED') return '竞赛已取消';
  if (contest.registrationOpen) return '报名开放中';
  if (contest.phase === 'ENDED') return '报名已结束';
  return '报名未开放';
}

async function load() {
  loading.value = true;
  error.value = '';
  try {
    contests.value = await listContests();
  } catch (reason) {
    error.value = reason instanceof Error ? reason.message : '竞赛列表加载失败';
  } finally {
    loading.value = false;
  }
}

onMounted(() => void load());
</script>

<template>
  <div class="page-stack">
    <section class="home-intro">
      <div>
        <p class="page-kicker">CodingStar 竞赛</p>
        <h1>竞赛</h1>
        <p class="page-subtitle">查看报名中的比赛、赛题编排与实时榜单。</p>
      </div>
      <div class="header-actions-inline">
        <RouterLink v-if="auth.isTeacher" to="/admin/contests" class="button button-secondary">管理竞赛</RouterLink>
        <button type="button" class="button button-secondary" :disabled="loading" @click="load">{{ loading ? '刷新中...' : '刷新' }}</button>
      </div>
    </section>

    <div v-if="error" class="alert alert-error">{{ error }}</div>

    <section class="content-panel">
      <div class="panel-toolbar panel-toolbar-compact">
        <div><h2>全部竞赛</h2><p>共 {{ contests.length }} 场竞赛，{{ runningCount }} 场正在进行。</p></div>
      </div>
      <div v-if="loading" class="table-loading">正在加载竞赛...</div>
      <div v-else-if="contests.length === 0" class="empty-state">
        <strong>暂无竞赛</strong>
        <span>竞赛发布后会显示在这里，先回题库练习吧。</span>
      </div>
      <div v-else class="contest-card-grid">
        <RouterLink
          v-for="contest in contests"
          :key="contest.contestId"
          class="contest-card"
          :to="`/contests/${contest.contestId}`"
        >
          <div class="contest-card-head">
            <h3>{{ contest.title }}</h3>
            <span :class="['contest-badge', `contest-mode-${contest.scoringMode.toLowerCase()}`]">{{ scoringModeLabel(contest.scoringMode) }}</span>
          </div>
          <div class="contest-card-meta">
            <span :class="['contest-phase', `contest-phase-${contest.phase.toLowerCase()}`]">{{ phaseLabel(contest.phase) }}</span>
            <span :class="['contest-registration', { open: contest.registrationOpen, registered: contest.registered }]">{{ registrationLabel(contest) }}</span>
          </div>
          <dl class="contest-card-times">
            <div><dt>竞赛时间</dt><dd>{{ formatDate(contest.startAt) }} ~ {{ formatDate(contest.endAt) }}</dd></div>
            <div><dt>报名时间</dt><dd>{{ formatDate(contest.registrationStartAt) }} ~ {{ formatDate(contest.registrationEndAt) }}</dd></div>
          </dl>
        </RouterLink>
      </div>
    </section>
  </div>
</template>
