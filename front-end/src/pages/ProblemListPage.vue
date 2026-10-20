<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { RouterLink } from 'vue-router';
import { favoriteProblem, listProblemTags, listProblems, unfavoriteProblem } from '../api/client';
import { useAuth } from '../stores/auth';
import type { ProblemDifficulty, ProblemSummary, ProblemTag } from '../types';

const auth = useAuth();
const problems = ref<ProblemSummary[]>([]);
const tags = ref<ProblemTag[]>([]);
const search = ref('');
const difficulty = ref<ProblemDifficulty | ''>('');
const selectedTags = ref<string[]>([]);
const favoriteOnly = ref(false);
const solvedOnly = ref(false);
const error = ref('');
const loading = ref(true);
const refreshing = ref(false);
const favoritePending = ref<string | null>(null);
let searchTimer: number | undefined;

const tagGroups = computed(() => ['ALGORITHM', 'DATA_STRUCTURE', 'TECHNIQUE', 'SYNTAX'].map((category) => ({
  category,
  tags: tags.value.filter((tag) => tag.category === category)
})));

function categoryLabel(category: string) {
  return ({ ALGORITHM: '算法', DATA_STRUCTURE: '数据结构', TECHNIQUE: '技巧', SYNTAX: '语法' } as Record<string, string>)[category] ?? category;
}

function difficultyLabel(value: ProblemDifficulty) {
  return ({ UNSET: '未设置', EASY: '简单', MEDIUM: '中等', HARD: '困难' } as Record<ProblemDifficulty, string>)[value];
}

function toggleTag(code: string) {
  selectedTags.value = selectedTags.value.includes(code)
    ? selectedTags.value.filter((item) => item !== code)
    : [...selectedTags.value, code];
}

async function loadProblems(showSpinner = false) {
  if (showSpinner) refreshing.value = true;
  error.value = '';
  try {
    problems.value = await listProblems({
      keyword: search.value,
      difficulty: difficulty.value || undefined,
      tagCodes: selectedTags.value,
      favoriteOnly: favoriteOnly.value,
      solvedOnly: solvedOnly.value
    });
  } catch (reason) {
    error.value = reason instanceof Error ? reason.message : '题库数据加载失败';
  } finally {
    loading.value = false;
    refreshing.value = false;
  }
}

async function toggleFavorite(problem: ProblemSummary) {
  if (!auth.isAuthenticated.value || favoritePending.value) {
    if (!auth.isAuthenticated.value) error.value = '收藏题目需要先登录。';
    return;
  }
  favoritePending.value = problem.id;
  error.value = '';
  const before = problem.favorite;
  problem.favorite = !before;
  try {
    const status = before ? await unfavoriteProblem(problem.id) : await favoriteProblem(problem.id);
    problem.favorite = status.favorite;
    problem.solved = status.solved;
  } catch (reason) {
    problem.favorite = before;
    error.value = reason instanceof Error ? reason.message : '收藏状态更新失败';
  } finally {
    favoritePending.value = null;
  }
}

watch([search, difficulty, selectedTags, favoriteOnly, solvedOnly], () => {
  if (searchTimer !== undefined) window.clearTimeout(searchTimer);
  searchTimer = window.setTimeout(() => void loadProblems(true), 250);
}, { deep: true });

onMounted(async () => {
  try {
    tags.value = await listProblemTags();
  } catch {
    tags.value = [];
  }
  await loadProblems();
});
</script>

<template>
  <div class="page-stack dashboard-page">
    <section class="home-intro">
      <div>
        <p class="page-kicker">在线判题</p>
        <h1>题库</h1>
        <p class="page-subtitle">按难度、算法、数据结构和个人进度寻找下一道题。</p>
      </div>
      <div class="home-metrics" aria-label="题库概览">
        <div><strong>{{ problems.length }}</strong><span>道题目</span></div>
        <div><strong>2</strong><span>支持语言</span></div>
      </div>
    </section>

    <div v-if="error" class="alert alert-error">{{ error }}</div>

    <section class="content-panel problem-filter-panel">
      <div class="panel-toolbar">
        <div><h2>题目筛选</h2><p>难度和知识点相互独立，可以组合使用。</p></div>
        <button type="button" class="button button-secondary" :disabled="refreshing" @click="loadProblems(true)">{{ refreshing ? '刷新中...' : '刷新' }}</button>
      </div>
      <div class="problem-filters">
        <label class="search-box"><span class="sr-only">搜索题目</span><input v-model="search" type="search" placeholder="搜索题目编号或标题" /></label>
        <label class="select-field"><span>难度</span><select v-model="difficulty"><option value="">全部难度</option><option value="UNSET">未设置</option><option value="EASY">简单</option><option value="MEDIUM">中等</option><option value="HARD">困难</option></select></label>
        <label v-if="auth.isAuthenticated.value" class="filter-check"><input v-model="favoriteOnly" type="checkbox" /><span>只看收藏</span></label>
        <label v-if="auth.isAuthenticated.value" class="filter-check"><input v-model="solvedOnly" type="checkbox" /><span>只看已解决</span></label>
      </div>
      <div v-if="tagGroups.some((group) => group.tags.length)" class="tag-filter-groups">
        <div v-for="group in tagGroups" :key="group.category" class="tag-filter-group">
          <strong>{{ categoryLabel(group.category) }}</strong>
          <button v-for="tag in group.tags" :key="tag.code" type="button" :class="['filter-tag', { active: selectedTags.includes(tag.code) }]" @click="toggleTag(tag.code)">{{ tag.displayName }}</button>
        </div>
      </div>
    </section>

    <section class="content-panel">
      <div class="panel-toolbar"><div><h2>全部题目</h2><p>共 {{ problems.length }} 道匹配题目</p></div></div>
      <div v-if="loading" class="table-loading">正在加载题库...</div>
      <div v-else-if="problems.length === 0" class="empty-state"><strong>没有找到匹配题目</strong><span>尝试修改难度、知识点或个人状态筛选条件。</span></div>
      <div v-else class="oj-table-wrap">
        <div class="oj-table problem-table">
          <div class="oj-table-head"><span>编号</span><span>题目</span><span>难度 / 知识点</span><span>时间 / 内存</span><span>状态</span><span /></div>
          <RouterLink v-for="problem in problems" :key="problem.id" class="oj-table-row problem-row" :to="`/problems/${problem.id}`">
            <span class="mono problem-id">{{ problem.id }}</span>
            <div class="problem-title-cell"><strong>{{ problem.title }}</strong><div class="problem-tag-list"><span v-for="tag in problem.tags" :key="tag.code" class="knowledge-tag">{{ tag.displayName }}</span><span v-if="problem.tags.length === 0" class="muted">无标签</span></div></div>
            <div><span :class="['difficulty-badge', `difficulty-${problem.difficulty.toLowerCase()}`]">{{ difficultyLabel(problem.difficulty) }}</span></div>
            <span>{{ problem.timeLimitMs }} ms / {{ problem.memoryLimitMb }} MB</span>
            <div class="problem-state-cell"><span v-if="problem.personalStateAvailable && problem.solved" class="solved-badge">已解决</span><button type="button" :class="['favorite-button', { active: problem.favorite }]" :disabled="favoritePending === problem.id" :aria-label="problem.personalStateAvailable ? (problem.favorite ? '取消收藏' : '收藏题目') : '登录后收藏'" @click.stop.prevent="toggleFavorite(problem)">{{ problem.personalStateAvailable ? (problem.favorite ? '★' : '☆') : '☆' }}</button></div>
            <span class="row-arrow" aria-hidden="true">→</span>
          </RouterLink>
        </div>
      </div>
    </section>
  </div>
</template>
