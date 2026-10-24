<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue';
import { RouterLink, useRoute, useRouter } from 'vue-router';
import { ApiError, errorMessage, getContestLeaderboard, getManagedContestLeaderboard } from '../api/client';
import type { ContestPhase, Leaderboard } from '../types';

const route = useRoute();
const router = useRouter();
const leaderboard = ref<Leaderboard | null>(null);
const loading = ref(true);
const error = ref('');
const refreshFailed = ref(false);

const contestId = computed(() => String(route.params.contestId ?? ''));
const isAdminView = computed(() => route.query.scope === 'admin');
const currentPage = computed(() => {
  const raw = Number(route.query.page);
  return Number.isInteger(raw) && raw > 0 ? raw : 1;
});
/** 无参赛者时契约给出 totalPages=0，此时直接显示空态而不是回落。 */
const totalPages = computed(() => leaderboard.value?.totalPages ?? 0);
/** ENDED 且场内非试做提交全部判完时后端给出 stable=true；字段缺失（undefined）一律按未稳定处理。 */
const isFinalResult = computed(() => leaderboard.value?.phase === 'ENDED' && leaderboard.value?.stable === true);
const isEndedUnstable = computed(() => leaderboard.value?.phase === 'ENDED' && leaderboard.value?.stable !== true);
const phaseLabels: Record<ContestPhase, string> = {
  UPCOMING: '未开始',
  RUNNING: '进行中',
  ENDED: '已结束',
  CANCELLED: '已取消'
};

let pollTimer: number | undefined;
let requestSequence = 0;

function phaseLabel(phase: ContestPhase) {
  return phaseLabels[phase] ?? phase;
}

function problemLabel(index: number) {
  return String.fromCharCode(65 + index);
}

function penaltyMinutes(seconds: number) {
  return Math.floor(Math.max(0, seconds) / 60);
}

function formatDate(value: string) {
  return value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '-';
}

function stopPolling() {
  if (pollTimer !== undefined) window.clearInterval(pollTimer);
  pollTimer = undefined;
}

function startPolling() {
  // 只有 RUNNING 需要轮询；UPCOMING 无公开入口，ENDED/CANCELLED 不再轮询。
  if (leaderboard.value?.phase !== 'RUNNING') {
    stopPolling();
    return;
  }
  if (pollTimer !== undefined) return;
  pollTimer = window.setInterval(() => void load(false), 10000);
}

async function load(showLoading = true) {
  const requestId = ++requestSequence;
  if (showLoading) loading.value = true;
  error.value = '';
  refreshFailed.value = false;
  try {
    const data = isAdminView.value
      ? await getManagedContestLeaderboard(contestId.value, currentPage.value, 50)
      : await getContestLeaderboard(contestId.value, currentPage.value, 50);
    if (requestId !== requestSequence) return;
    // 越界页回落第 1 页；totalPages=0（无参赛者）不算越界。
    if (data.totalPages > 0 && currentPage.value > data.totalPages) {
      void router.replace({ path: route.path, query: { ...route.query, page: '1' } });
      return;
    }
    leaderboard.value = data;
    startPolling();
  } catch (reason) {
    if (requestId !== requestSequence) return;
    const notFound = reason instanceof ApiError && (reason.code === 404 || reason.errorCode === 'CONTEST_NOT_FOUND');
    if (notFound) {
      stopPolling();
      leaderboard.value = null;
      error.value = errorMessage(reason, '该竞赛榜单不存在或已下线。');
    } else {
      refreshFailed.value = true;
      error.value = errorMessage(reason, '榜单加载失败，已保留上一次成功数据。');
    }
  } finally {
    if (requestId === requestSequence) loading.value = false;
  }
}

function changePage(nextPage: number) {
  if (nextPage < 1 || nextPage > totalPages.value || nextPage === currentPage.value) return;
  void router.push({ path: route.path, query: { ...route.query, page: String(nextPage) } });
}

watch([contestId, currentPage, isAdminView], () => void load(), { immediate: true });
onUnmounted(stopPolling);
</script>

<template>
  <div class="page-stack">
    <div class="problem-breadcrumb"><RouterLink to="/contests">竞赛</RouterLink><span>/</span><RouterLink :to="`/contests/${contestId}`">{{ leaderboard?.contestTitle || `竞赛 #${contestId}` }}</RouterLink><span>/</span><span>榜单</span></div>

    <div v-if="loading && !leaderboard" class="loading-state">正在加载榜单...</div>
    <template v-else>
      <div v-if="error" :class="['alert', refreshFailed ? 'alert-warning' : 'alert-error']">{{ error }}</div>

      <section v-if="leaderboard" class="content-panel">
        <div class="panel-toolbar">
          <div>
            <h2>{{ leaderboard.contestTitle }} · 榜单</h2>
            <p>
              {{ leaderboard.scoringMode }} 赛制 · {{ phaseLabel(leaderboard.phase) }} ·
              {{ formatDate(leaderboard.startAt) }} ~ {{ formatDate(leaderboard.endAt) }}
            </p>
          </div>
          <div class="header-actions-inline">
            <span v-if="isFinalResult" class="leaderboard-final-badge">最终结果</span>
            <RouterLink :to="`/contests/${contestId}`" class="button button-secondary">返回竞赛详情</RouterLink>
            <button type="button" class="button button-secondary" :disabled="loading" @click="load(true)">{{ loading ? '刷新中...' : '刷新' }}</button>
          </div>
        </div>

        <div v-if="leaderboard?.synchronizing" class="alert alert-warning leaderboard-stability-notice">
          <span>评测变更正在同步，当前榜单尚非最终结果。服务恢复后会继续处理，可手动刷新查看进度。</span>
        </div>
        <div v-else-if="isEndedUnstable" class="alert alert-warning leaderboard-stability-notice">
          <span>结果尚未稳定（仍有待判提交）。榜单已停止自动刷新，可手动刷新查看最新结果。</span>
          <button type="button" class="button button-secondary" :disabled="loading" @click="load(true)">{{ loading ? '刷新中...' : '手动刷新' }}</button>
        </div>

        <div v-if="leaderboard.totalParticipants === 0" class="empty-state">
          <strong>暂无参赛者</strong>
          <span>竞赛开始后，提交结果会实时更新到榜单。</span>
        </div>
        <div v-else class="oj-table-wrap">
          <div class="contest-leaderboard-table" :style="{ '--contest-problem-count': Math.max(1, leaderboard.problems.length) }">
            <div class="leaderboard-row leaderboard-head">
              <span>名次</span>
              <span>选手</span>
              <span>{{ leaderboard.scoringMode === 'ICPC' ? '过题数 / 罚时' : '总分' }}</span>
              <span v-for="(problem, index) in leaderboard.problems" :key="problem.problemKey ?? problem.orderIndex ?? index" :title="leaderboard.matrixKind === 'FULL' ? problem.title : undefined">{{ problemLabel(index) }}</span>
            </div>
            <div v-for="entry in leaderboard.entries" :key="entry.rowToken" class="leaderboard-row">
              <span class="leaderboard-rank">{{ entry.rank }}</span>
              <strong>{{ entry.nickname }}</strong>
              <span v-if="leaderboard.scoringMode === 'ICPC'">
                <strong>{{ entry.solvedCount }}</strong> 题 · 罚时 {{ penaltyMinutes(entry.penaltySeconds) }} 分钟
              </span>
              <span v-else class="leaderboard-score">{{ entry.totalScore }} 分</span>
              <span
                v-for="(cell, index) in entry.cells"
                :key="`${entry.rowToken}-${index}`"
                :class="['leaderboard-cell', `leaderboard-cell-${cell.result.toLowerCase()}`, { pending: cell.pending }]"
              >
                <template v-if="cell.pending && cell.result === 'NOT_SUBMITTED'">待判</template>
                <template v-else-if="cell.result === 'SOLVED'">
                  <template v-if="leaderboard.scoringMode === 'IOI'"><strong>{{ cell.score ?? 0 }}</strong> 分</template>
                  <template v-else><strong>✓</strong></template>
                  <small v-if="cell.wrongAttempts > 0">错误 {{ cell.wrongAttempts }} 次</small>
                  <small v-if="cell.solveTimeMinutes !== null">{{ Math.floor(cell.solveTimeMinutes) }} 分钟</small>
                </template>
                <template v-else-if="cell.result === 'JUDGE_FAILED'">判题失败</template>
                <template v-else-if="cell.result === 'WRONG_ATTEMPTS'">错误 {{ cell.wrongAttempts }} 次</template>
                <template v-else>—</template>
                <small v-if="cell.pending && cell.result !== 'NOT_SUBMITTED'" class="leaderboard-cell-pending">待判</small>
              </span>
            </div>
          </div>
        </div>

        <div v-if="leaderboard.totalParticipants > 0" class="contest-pagination">
          <button type="button" class="button button-secondary" :disabled="currentPage <= 1" @click="changePage(currentPage - 1)">上一页</button>
          <span>第 {{ currentPage }} / {{ totalPages }} 页，共 {{ leaderboard.totalParticipants }} 位参赛者</span>
          <button type="button" class="button button-secondary" :disabled="currentPage >= totalPages" @click="changePage(currentPage + 1)">下一页</button>
        </div>
      </section>
    </template>
  </div>
</template>
