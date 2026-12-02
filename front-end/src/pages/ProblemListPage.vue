<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { RouterLink } from 'vue-router';
import { favoriteProblem, listProblemTags, unfavoriteProblem } from '../api/client';
import ProblemTagPicker from '../components/ProblemTagPicker.vue';
import { useProblemSearch } from '../composables/useProblemSearch';
import { useAuth } from '../stores/auth';
import type { ProblemDifficulty, ProblemSummary, ProblemTag } from '../types';

const { isAuthenticated } = useAuth();
const { draft, problems, loading, error, search, clear, retry, pendingChanges, updatePersonalStatus } = useProblemSearch();
const tags = ref<ProblemTag[]>([]);
const loadingTags = ref(true);
const tagError = ref('');
const favoriteError = ref('');
const favoritePending = ref<string | null>(null);
const difficultyLabels: Record<ProblemDifficulty, string> = {
  UNSET: '未设置', EASY: '简单', MEDIUM: '中等', HARD: '困难'
};
const tagNames = computed(() => new Map(tags.value.map((tag) => [tag.code, tag.displayName])));
const removeTag = (code: string) => {
  draft.tagCodes = draft.tagCodes.filter((selected) => selected !== code);
};
const loadTags = async () => {
  loadingTags.value = true;
  tagError.value = '';
  try {
    tags.value = await listProblemTags();
  } catch (reason) {
    tagError.value = reason instanceof Error ? reason.message : '知识点加载失败';
  } finally {
    loadingTags.value = false;
  }
};
const toggleFavorite = async (problem: ProblemSummary) => {
  if (favoritePending.value || !isAuthenticated.value) return;
  favoritePending.value = problem.id;
  favoriteError.value = '';
  try {
    const status = problem.favorite ? await unfavoriteProblem(problem.id) : await favoriteProblem(problem.id);
    updatePersonalStatus(problem.id, status);
  } catch (reason) {
    favoriteError.value = reason instanceof Error ? reason.message : '收藏状态更新失败';
  } finally {
    favoritePending.value = null;
  }
};
onMounted(loadTags);
</script>

<template>
  <div class="bank-page">
    <h1>题库</h1>
    <form class="content-panel bank-filters" role="search" aria-label="题目筛选" @submit.prevent="search()">
      <div class="bank-query">
        <label class="bank-field">
          <span>关键词</span>
          <input v-model="draft.keyword" type="search" placeholder="输入题号 Pxxxxx 或题目标题" />
        </label>
        <label class="bank-field">
          <span id="difficulty-label">难度</span>
          <select v-model="draft.difficulty" aria-labelledby="difficulty-label">
            <option value="">全部难度</option>
            <option v-for="(label, value) in difficultyLabels" :key="value" :value="value">{{ label }}</option>
          </select>
        </label>
        <div class="bank-field">
          <span>知识点</span>
          <ProblemTagPicker v-model="draft.tagCodes" :tags="tags" :loading="loadingTags" :error="tagError" @retry="loadTags" />
        </div>
        <button class="button button-primary" type="submit">搜索</button>
      </div>
      <div class="bank-options">
        <template v-if="isAuthenticated">
          <label><input v-model="draft.favoriteOnly" type="checkbox" /> 只看收藏</label>
          <label><input v-model="draft.solvedOnly" type="checkbox" /> 只看已解决</label>
        </template>
        <button class="bank-clear" type="button" @click="clear()">清空条件</button>
      </div>
      <div v-if="draft.keyword || draft.difficulty || draft.favoriteOnly || draft.solvedOnly || draft.tagCodes.length"
        class="bank-chips" role="group" aria-labelledby="selected-conditions">
        <span id="selected-conditions">已选条件</span>
        <button v-if="draft.keyword" type="button" aria-label="移除关键词" @click="draft.keyword = ''">
          {{ draft.keyword }} <span aria-hidden="true">×</span>
        </button>
        <button v-if="draft.difficulty" type="button" aria-label="移除难度" @click="draft.difficulty = ''">
          {{ difficultyLabels[draft.difficulty] }} <span aria-hidden="true">×</span>
        </button>
        <button v-if="draft.favoriteOnly" type="button" aria-label="移除只看收藏" @click="draft.favoriteOnly = false">
          只看收藏 <span aria-hidden="true">×</span>
        </button>
        <button v-if="draft.solvedOnly" type="button" aria-label="移除只看已解决" @click="draft.solvedOnly = false">
          只看已解决 <span aria-hidden="true">×</span>
        </button>
        <button v-for="code in draft.tagCodes" :key="code" type="button" :aria-label="'移除' + (tagNames.get(code) ?? code)" @click="removeTag(code)">
          {{ tagNames.get(code) ?? code }} <span aria-hidden="true">×</span>
        </button>
      </div>
    </form>

    <section class="content-panel bank-results" aria-labelledby="bank-results-title" :aria-busy="loading">
      <header>
        <h2 id="bank-results-title">题目列表</h2>
        <span v-if="!error" aria-live="polite">{{ loading ? '正在加载…' : '共 ' + problems.length + ' 道' }}</span>
        <small v-if="pendingChanges">筛选条件待搜索</small>
      </header>
      <p v-if="error" class="alert alert-error" role="alert">
        {{ error }} <button type="button" @click="retry()">重试搜索</button>
      </p>
      <p v-else-if="favoriteError" class="alert alert-error" role="alert">{{ favoriteError }}</p>
      <div v-if="!loading && !error && !problems.length" class="empty-state">没有找到匹配题目</div>
      <div v-if="problems.length" class="bank-table-wrap" tabindex="0" aria-label="题目列表，可横向滚动">
        <table>
          <thead><tr><th>状态</th><th>题号</th><th>题目</th><th>难度</th><th>知识点</th><th>收藏</th></tr></thead>
          <tbody>
            <tr v-for="problem in problems" :key="problem.id">
              <td><span v-if="problem.personalStateAvailable" :class="{ 'bank-solved': problem.solved }">{{ problem.solved ? '已解决' : '未解决' }}</span></td>
              <td class="problem-id">{{ problem.id }}</td>
              <td><RouterLink class="bank-title" :to="'/problems/' + problem.id">{{ problem.title }}</RouterLink></td>
              <td><span :class="['difficulty-badge', 'difficulty-' + problem.difficulty.toLowerCase()]">{{ difficultyLabels[problem.difficulty] }}</span></td>
              <td><div class="problem-tag-list"><span v-for="tag in problem.tags" :key="tag.code" class="knowledge-tag">{{ tag.displayName }}</span></div></td>
              <td>
                <button type="button" :class="['favorite-button', { active: problem.favorite }]"
                  :aria-pressed="problem.favorite" :aria-label="isAuthenticated ? (problem.favorite ? '取消收藏' : '收藏题目') : '登录后收藏'"
                  :disabled="!!favoritePending || !isAuthenticated" @click="toggleFavorite(problem)">
                  <span aria-hidden="true">{{ problem.favorite ? '★' : '☆' }}</span>
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>
  </div>
</template>

<style scoped>
.bank-page { display: grid; gap: 1rem; min-width: 0; }
.bank-page h1 { margin: 0; font-size: var(--text-2xl); }
.bank-filters { display: grid; gap: .85rem; padding: 1.1rem 1.25rem; }
.bank-query { display: grid; grid-template-columns: minmax(11rem, 1fr) minmax(7rem, 12rem) auto auto; gap: .75rem; align-items: end; }
.bank-field { display: grid; gap: .35rem; min-width: 0; font-size: var(--text-sm); font-weight: 600; }
.bank-field input, .bank-field select { width: 100%; min-height: 38px; padding: .4rem .65rem; border: 1px solid var(--border-strong); border-radius: var(--radius-sm); background: var(--surface-0); font: inherit; font-weight: 400; }
.bank-filters :deep(.button) { border-radius: var(--radius-sm); }
.bank-options, .bank-chips { display: flex; flex-wrap: wrap; align-items: center; gap: .5rem 1rem; font-size: var(--text-sm); }
.bank-options label { display: inline-flex; gap: .35rem; align-items: center; }
.bank-clear { margin-left: auto; color: var(--accent-hover); }
.bank-chips { gap: .4rem; }
.bank-chips button { display: inline-flex; align-items: center; max-width: 100%; overflow-wrap: anywhere; gap: .45rem; border-radius: var(--radius-full); padding: .2rem .6rem; background: var(--accent-soft); color: var(--accent-hover); }
.bank-results { min-width: 0; }
.bank-results header { display: flex; align-items: baseline; flex-wrap: wrap; gap: .6rem; padding: 1rem 1.25rem; }
.bank-results h2 { margin: 0; font-size: var(--text-lg); }
.bank-results header span, .bank-results header small { color: var(--text-secondary); font-size: var(--text-sm); }
.bank-results header small { margin-left: auto; }
.bank-table-wrap { overflow-x: auto; }
.bank-results table { width: 100%; border-collapse: collapse; font-size: var(--text-sm); text-align: left; }
.bank-results th, .bank-results td { padding: .55rem .8rem; border-top: 1px solid var(--border); }
.bank-results th { white-space: nowrap; font-size: var(--text-xs); color: var(--text-secondary); background: var(--surface-1); }
.bank-results td:first-child, .bank-results td:nth-child(4) { white-space: nowrap; }
.bank-results td:first-child { color: var(--text-secondary); font-size: var(--text-xs); }
.bank-results td:nth-child(3) { width: 36%; min-width: 8rem; overflow-wrap: anywhere; }
.bank-results td:nth-child(5) { width: 30%; min-width: 8rem; }
.bank-results td:last-child, .bank-results th:last-child { text-align: center; }
.bank-results tr:hover td { background: var(--surface-1); }
.bank-title { font-weight: 600; color: var(--accent-hover); }
.bank-title:hover { text-decoration: underline; }
.bank-solved { color: #087448; font-weight: 650; }
@media (max-width: 680px) {
  .bank-filters { padding: .85rem; }
  .bank-query { grid-template-columns: repeat(3, minmax(0, 1fr)); gap: .5rem; }
  .bank-field:first-child { grid-column: 1 / -1; }
  .bank-filters :deep(.button) { padding-inline: .35rem; }
}
</style>
