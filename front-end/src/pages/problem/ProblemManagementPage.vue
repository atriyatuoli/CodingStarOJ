<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { RouterLink } from 'vue-router';
import { archiveProblem, listManagedProblems, restoreProblem } from '../../api/client';
import type { ProblemAdminSummary } from '../../types';

type StatusFilter = 'PUBLISHED' | 'DRAFT' | 'ARCHIVED' | 'ALL';
type PendingAction = { type: 'ARCHIVE' | 'RESTORE'; problem: ProblemAdminSummary };

const problems = ref<ProblemAdminSummary[]>([]);
const statusFilter = ref<StatusFilter>('PUBLISHED');
const query = ref('');
const loading = ref(true);
const mutating = ref(false);
const error = ref('');
const message = ref('');
const pendingAction = ref<PendingAction | null>(null);

const publishedCount = computed(() => problems.value.filter((problem) => !problem.archived && problem.publicationStatus === 'PUBLISHED').length);
const draftCount = computed(() => problems.value.filter((problem) => !problem.archived && problem.publicationStatus === 'DRAFT').length);
const archivedCount = computed(() => problems.value.filter((problem) => problem.archived).length);
const filteredProblems = computed(() => {
  const needle = query.value.trim().toLocaleLowerCase();
  return problems.value.filter((problem) => {
    if (statusFilter.value === 'PUBLISHED' && (problem.archived || problem.publicationStatus !== 'PUBLISHED')) return false;
    if (statusFilter.value === 'DRAFT' && (problem.archived || problem.publicationStatus !== 'DRAFT')) return false;
    if (statusFilter.value === 'ARCHIVED' && !problem.archived) return false;
    return !needle || problem.id.toLocaleLowerCase().includes(needle) || problem.title.toLocaleLowerCase().includes(needle);
  });
});

async function load() {
  loading.value = true;
  error.value = '';
  try {
    problems.value = await listManagedProblems();
  } catch (reason) {
    error.value = reason instanceof Error ? reason.message : '题目列表加载失败';
  } finally {
    loading.value = false;
  }
}

function askToArchive(problem: ProblemAdminSummary) { pendingAction.value = { type: 'ARCHIVE', problem }; }
function askToRestore(problem: ProblemAdminSummary) { pendingAction.value = { type: 'RESTORE', problem }; }

async function confirmAction() {
  const action = pendingAction.value;
  if (!action || mutating.value) return;
  mutating.value = true;
  error.value = '';
  message.value = '';
  try {
    if (action.type === 'ARCHIVE') {
      await archiveProblem(action.problem.id);
      message.value = `“${action.problem.title}”已归档。`;
    } else {
      await restoreProblem(action.problem.id);
      message.value = `“${action.problem.title}”已恢复。`;
    }
    pendingAction.value = null;
    await load();
  } catch (reason) {
    error.value = reason instanceof Error ? reason.message : '题目状态更新失败';
  } finally {
    mutating.value = false;
  }
}

function difficultyLabel(value: ProblemAdminSummary['difficulty']) {
  return ({ UNSET: '未设置', EASY: '简单', MEDIUM: '中等', HARD: '困难' } as Record<string, string>)[value] ?? '未设置';
}
const statusLabel = (problem: ProblemAdminSummary) => {
  if (problem.archived) return '已归档';
  if (problem.publicationStatus === 'DRAFT') return problem.referenceReady ? '待审核发布' : '草稿';
  if (!problem.referenceReady) return '已发布 · 标程未就绪';
  if (problem.hiddenByContest === true) return '已发布 · 赛题未公开';
  if (problem.hiddenByContest === false) return '已公开';
  return '已发布 · 公开状态未知';
};
const statusClass = (problem: ProblemAdminSummary) => {
  if (problem.archived) return 'state-archived';
  return problem.publicationStatus === 'PUBLISHED' && problem.referenceReady && problem.hiddenByContest === false
    ? 'state-active'
    : 'state-draft';
};
function formatDate(value: string) { return new Date(value).toLocaleString('zh-CN', { hour12: false }); }

onMounted(() => void load());
</script>

<template>
  <div class="page-stack management-page">
    <header class="admin-page-header">
      <div><p class="page-kicker">管理后台</p><h1>题目管理</h1><p class="page-subtitle">维护题面、标程和正式评测数据。</p></div>
      <div class="header-actions-inline management-links">
        <RouterLink to="/admin/problem-tags" class="button button-secondary">知识点管理</RouterLink>
        <RouterLink to="/admin/coach/evaluations" class="button button-secondary">教练盲评</RouterLink>
        <RouterLink to="/admin/coach/assignments" class="button button-secondary">作业辅导限制</RouterLink>
        <RouterLink to="/admin/contests" class="button button-secondary">竞赛管理</RouterLink>
        <RouterLink to="/admin/problem-generations/new" class="button button-secondary">AI 自动出题</RouterLink>
        <RouterLink to="/admin/problems/new" class="button button-primary">新建题目</RouterLink>
      </div>
    </header>

    <div class="admin-stats">
      <button type="button" :class="{ active: statusFilter === 'PUBLISHED' }" @click="statusFilter = 'PUBLISHED'"><span>已发布</span><strong>{{ publishedCount }}</strong></button>
      <button type="button" :class="{ active: statusFilter === 'DRAFT' }" @click="statusFilter = 'DRAFT'"><span>草稿</span><strong>{{ draftCount }}</strong></button>
      <button type="button" :class="{ active: statusFilter === 'ARCHIVED' }" @click="statusFilter = 'ARCHIVED'"><span>已归档</span><strong>{{ archivedCount }}</strong></button>
      <button type="button" :class="{ active: statusFilter === 'ALL' }" @click="statusFilter = 'ALL'"><span>全部题目</span><strong>{{ problems.length }}</strong></button>
    </div>

    <div v-if="error" class="alert alert-error">{{ error }}</div>
    <div v-if="message" class="alert alert-success">{{ message }}</div>

    <section class="content-panel">
      <div class="panel-toolbar">
        <div><h2>{{ statusFilter === 'PUBLISHED' ? '已发布的题目' : statusFilter === 'DRAFT' ? '草稿题目' : statusFilter === 'ARCHIVED' ? '已归档题目' : '全部题目' }}</h2><p>共 {{ filteredProblems.length }} 条记录</p></div>
        <label class="search-box"><span class="sr-only">搜索题目</span><input v-model="query" type="search" placeholder="搜索题目编号或标题" /></label>
      </div>

      <div v-if="loading" class="table-loading">正在加载题目...</div>
      <div v-else-if="filteredProblems.length === 0" class="empty-state"><strong>当前没有题目</strong><span>新建题目或切换状态筛选后再试。</span></div>
      <div v-else class="oj-table-wrap">
        <div class="oj-table management-table">
          <div class="oj-table-head"><span>状态</span><span>题目</span><span>限制</span><span>语言</span><span>更新时间</span><span>操作</span></div>
          <div v-for="problem in filteredProblems" :key="problem.id" class="oj-table-row management-row">
            <span :class="['problem-state', statusClass(problem)]">{{ statusLabel(problem) }}</span>
            <div class="managed-problem-name"><RouterLink :to="`/problems/${problem.id}`"><strong>{{ problem.title }}</strong></RouterLink><span class="mono">{{ problem.id }}</span><div class="problem-meta-badges"><span :class="['difficulty-badge', `difficulty-${problem.difficulty.toLowerCase()}`]">{{ difficultyLabel(problem.difficulty) }}</span><span v-for="tag in problem.tags" :key="tag.code" class="knowledge-tag">{{ tag.displayName }}</span><span v-if="problem.tags.length === 0" class="muted">无标签</span></div></div>
            <span>{{ problem.timeLimitMs }} ms / {{ problem.memoryLimitMb }} MB</span>
            <span class="language-list">{{ problem.supportedLanguages.join(' / ') }}</span>
            <time>{{ formatDate(problem.updatedAt) }}</time>
            <div class="row-actions">
              <RouterLink :to="`/admin/problems/${problem.id}/edit`" class="text-button">编辑</RouterLink>
              <button v-if="problem.archived" type="button" class="text-button" @click="askToRestore(problem)">恢复</button>
              <button v-else type="button" class="text-button text-danger" @click="askToArchive(problem)">归档</button>
            </div>
          </div>
        </div>
      </div>
    </section>

    <div v-if="pendingAction" class="modal-backdrop" @click.self="pendingAction = null">
      <section class="confirm-dialog" role="alertdialog" aria-modal="true" aria-labelledby="confirm-title">
        <p class="page-kicker">确认操作</p>
        <h2 id="confirm-title">{{ pendingAction.type === 'ARCHIVE' ? '归档题目' : '恢复题目' }}</h2>
        <p v-if="pendingAction.type === 'ARCHIVE'">归档后，“{{ pendingAction.problem.title }}”将从学生题库移除并停止接收新提交。</p>
        <p v-else>恢复后，“{{ pendingAction.problem.title }}”会解除归档。公开题库仍按发布、标程就绪和赛题公开状态展示。</p>
        <div class="dialog-actions"><button type="button" class="button button-secondary" :disabled="mutating" @click="pendingAction = null">取消</button><button type="button" :class="pendingAction.type === 'ARCHIVE' ? 'button button-danger' : 'button button-primary'" :disabled="mutating" @click="confirmAction">{{ mutating ? '处理中...' : '确认' }}</button></div>
      </section>
    </div>
  </div>
</template>

<style scoped>
.management-links { flex-wrap: wrap; }
.management-links > * { white-space: nowrap; }
</style>
