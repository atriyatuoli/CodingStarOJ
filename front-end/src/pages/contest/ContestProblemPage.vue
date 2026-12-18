<script setup lang="ts">
import { computed, defineAsyncComponent, onBeforeUnmount, ref, watch } from 'vue';
import { RouterLink, useRoute } from 'vue-router';
import { ApiError, createSubmissionSender, errorMessage, getContest, getContestProblem } from '../../api/client';
import CodeEditor from '../../components/shared/CodeEditor.vue';
import ProblemWorkspaceLayout from '../../components/problem/ProblemWorkspaceLayout.vue';
import { codeFileName, codeTemplates, languageLabel } from '../../editor/codeTemplates';
import type { ContestDetail, Language, Problem } from '../../types';

const StatementRenderer = defineAsyncComponent(() => import('../../statement/StatementRenderer.vue'));

const route = useRoute();
const contestId = computed(() => String(route.params.contestId ?? ''));
const problemKey = computed(() => String(route.params.problemKey ?? ''));

const contest = ref<ContestDetail | null>(null);
const problem = ref<Problem | null>(null);
const language = ref<Language>('JAVA21');
const sourceCode = ref(codeTemplates.JAVA21);
const loading = ref(true);
const submitting = ref(false);
const error = ref('');
const unavailableMessage = ref('');
const successMessage = ref('');
const submittedId = ref<number | null>(null);
let requestSequence = 0;

const selectedLimits = computed(() => problem.value?.languageLimits?.[language.value] ?? problem.value);
const displaySamples = computed(() => {
  const current = problem.value;
  if (!current) return [];
  if (Array.isArray(current.samples) && current.samples.length > 0) {
    return current.samples.map((sample, index) => ({
      index: sample.index ?? index + 1,
      inputData: sample.inputData ?? '',
      outputData: sample.outputData ?? ''
    }));
  }
  if (current.sampleInput || current.sampleOutput) {
    return [{ index: 1, inputData: current.sampleInput ?? '', outputData: current.sampleOutput ?? '' }];
  }
  return [];
});

function draftKey(id: string, targetLanguage: Language) {
  return `codingstaroj.contest-draft.${encodeURIComponent(contestId.value)}.${encodeURIComponent(id)}.${targetLanguage}`;
}

function readDraft(id: string, targetLanguage: Language) {
  try {
    return window.localStorage.getItem(draftKey(id, targetLanguage));
  } catch {
    return null;
  }
}

function initialCode(id: string, targetLanguage: Language) {
  const draft = readDraft(id, targetLanguage);
  if (draft !== null) return draft;
  return codeTemplates[targetLanguage];
}

function saveDraft() {
  if (!problem.value) return;
  try {
    window.localStorage.setItem(draftKey(problem.value.id, language.value), sourceCode.value);
  } catch {
    // 本地草稿不可用时不影响正常提交。
  }
}

function selectLanguage(event: Event) {
  if (!problem.value) return;
  saveDraft();
  const nextLanguage = (event.target as HTMLSelectElement).value as Language;
  language.value = nextLanguage;
  sourceCode.value = initialCode(problem.value.id, nextLanguage);
}

function resetTemplate() {
  if (!problem.value) return;
  if (!window.confirm(`确定恢复 ${languageLabel(language.value)} 默认模板吗？当前本地草稿会被覆盖。`)) return;
  try {
    window.localStorage.removeItem(draftKey(problem.value.id, language.value));
  } catch {
    // 忽略本地存储异常。
  }
  sourceCode.value = codeTemplates[language.value];
}

async function loadContestTitle(requestId: number) {
  if (!contestId.value) return;
  try {
    const data = await getContest(contestId.value);
    if (requestId !== requestSequence) return;
    contest.value = data;
  } catch {
    if (requestId !== requestSequence) return;
    contest.value = null;
  }
}

async function loadProblem(requestId: number) {
  loading.value = true;
  error.value = '';
  unavailableMessage.value = '';
  successMessage.value = '';
  submittedId.value = null;
  problem.value = null;
  if (!contestId.value || !problemKey.value) {
    unavailableMessage.value = '竞赛题目地址不完整。';
    loading.value = false;
    return;
  }
  try {
    const data = await getContestProblem(contestId.value, problemKey.value);
    if (requestId !== requestSequence) return;
    problem.value = data;
    language.value = data.supportedLanguages[0] ?? 'JAVA21';
    sourceCode.value = initialCode(data.id, language.value);
  } catch (reason) {
    if (requestId !== requestSequence) return;
    if (reason instanceof ApiError && (reason.code === 404 || reason.errorCode === 'PROBLEM_NOT_FOUND' || reason.errorCode === 'CONTEST_NOT_FOUND')) {
      unavailableMessage.value = '暂时无法进入该竞赛题目：可能尚未开赛、你还没有报名，或该题不属于本场竞赛。';
    } else {
      error.value = errorMessage(reason, '竞赛题目加载失败');
    }
  } finally {
    if (requestId === requestSequence) loading.value = false;
  }
}

const sendSubmission = createSubmissionSender();

async function submit() {
  const current = problem.value;
  if (!current || submitting.value) return;
  if (!sourceCode.value.trim()) {
    error.value = '请先编写代码再提交。';
    return;
  }
  submitting.value = true;
  error.value = '';
  saveDraft();
  try {
    const result = await sendSubmission(problemKey.value, language.value, sourceCode.value, Number(contestId.value));
    submittedId.value = result.submissionId;
    successMessage.value = `提交已受理，${result.status === 'WAITING_REJUDGE' ? '等待重测生效' : result.status === 'WAITING_DISPATCH' ? '等待派发' : '正在判题'}（提交编号 #${result.submissionId}）。` + (contest.value && contest.value.phase !== 'RUNNING' && contest.value.phase !== 'ENDED' ? '该提交为教师试做，不会进入榜单。' : '成绩稍后会更新到榜单。');
  } catch (reason) {
    error.value = errorMessage(reason, '提交失败，请稍后重试');
  } finally {
    submitting.value = false;
  }
}

watch([contestId, problemKey], () => {
  const requestId = ++requestSequence;
  void loadContestTitle(requestId);
  void loadProblem(requestId);
}, { immediate: true });

onBeforeUnmount(saveDraft);
</script>

<template>
  <div v-if="loading && !problem" class="loading-state">正在加载竞赛题目...</div>
  <div v-else-if="unavailableMessage" class="page-stack">
    <div class="problem-breadcrumb"><RouterLink to="/contests">竞赛</RouterLink><span>/</span><RouterLink :to="`/contests/${contestId}`">竞赛详情</RouterLink></div>
    <div class="notice notice-warning">{{ unavailableMessage }}</div>
    <div class="header-actions-inline">
      <RouterLink :to="`/contests/${contestId}`" class="button button-secondary">返回竞赛详情</RouterLink>
      <RouterLink to="/contests" class="button button-secondary">返回竞赛列表</RouterLink>
    </div>
  </div>
  <div v-else-if="!problem" class="page-stack">
    <div class="alert alert-error">{{ error || '竞赛题目不存在' }}</div>
    <RouterLink :to="`/contests/${contestId}`" class="button button-secondary">返回竞赛详情</RouterLink>
  </div>
  <div v-else class="page-stack problem-page">
    <div class="problem-breadcrumb">
      <RouterLink to="/contests">竞赛</RouterLink><span>/</span>
      <RouterLink :to="`/contests/${contestId}`">{{ contest?.title || `竞赛 #${contestId}` }}</RouterLink><span>/</span>
      <span>{{ problemKey }}</span>
    </div>

    <div class="contest-problem-header">
      <div>
        <p class="page-kicker">竞赛题目</p>
        <strong>{{ contest?.title || `竞赛 #${contestId}` }}</strong>
      </div>
      <div class="header-actions-inline">
        <RouterLink :to="`/contests/${contestId}`" class="button button-secondary">返回竞赛</RouterLink>
        <RouterLink v-if="contest && contest.phase !== 'UPCOMING' && contest.phase !== 'CANCELLED'" :to="`/contests/${contestId}/leaderboard`" class="button button-secondary">查看榜单</RouterLink>
      </div>
    </div>

    <div v-if="error" class="alert alert-error">{{ error }}</div>
    <div v-if="contest && (contest.phase === 'UPCOMING' || contest.phase === 'CANCELLED')" class="notice notice-warning">教师赛前试做：本场竞赛尚未开始，提交仅用于验证，不会进入榜单。</div>
    <div v-if="successMessage" class="alert alert-success" role="status">
      {{ successMessage }}
      <RouterLink v-if="contest && contest.phase !== 'UPCOMING' && contest.phase !== 'CANCELLED'" :to="`/contests/${contestId}/leaderboard`" class="text-button">前往榜单</RouterLink>
      <RouterLink v-if="submittedId !== null" :to="`/submissions/${submittedId}`" class="text-button">查看我的提交</RouterLink>
    </div>

    <ProblemWorkspaceLayout>
      <template #statement>
        <article id="problem-statement" class="statement-card">
          <header class="statement-header">
            <div>
              <p class="page-kicker">题目 {{ problem.id }}</p>
              <h1>{{ problem.title }}</h1>
            </div>
            <div class="problem-limits">
              <span><strong>{{ selectedLimits?.timeLimitMs }}</strong> ms</span>
              <span><strong>{{ selectedLimits?.memoryLimitMb }}</strong> MB</span>
            </div>
          </header>

          <div v-if="problem.statementContent" class="statement-body statement-rich-body">
            <StatementRenderer :source="problem.statementContent" :format="problem.statementFormat" />
            <section v-if="displaySamples.length" class="statement-section public-samples-section">
              <h2>公开样例</h2>
              <div class="sample-stack">
                <article v-for="sample in displaySamples" :key="`rich-sample-${sample.index}`" class="sample-card">
                  <div class="sample-card-title">样例 {{ sample.index }}</div>
                  <div class="sample-grid">
                    <div><div class="code-label">输入</div><pre>{{ sample.inputData || '（无输入）' }}</pre></div>
                    <div><div class="code-label">输出</div><pre>{{ sample.outputData }}</pre></div>
                  </div>
                </article>
              </div>
            </section>
          </div>
          <div v-else class="statement-body">
            <p class="statement-lead">{{ problem.description }}</p>
            <section class="statement-section"><h2>输入说明</h2><p>{{ problem.inputDescription }}</p></section>
            <section class="statement-section"><h2>输出说明</h2><p>{{ problem.outputDescription }}</p></section>
            <section v-if="displaySamples.length" class="statement-section"><h2>样例</h2>
              <div class="sample-stack">
                <article v-for="sample in displaySamples" :key="`sample-${sample.index}`" class="sample-card">
                  <div class="sample-card-title">样例 {{ sample.index }}</div>
                  <div class="sample-grid">
                    <div><div class="code-label">输入</div><pre>{{ sample.inputData || '（无输入）' }}</pre></div>
                    <div><div class="code-label">输出</div><pre>{{ sample.outputData }}</pre></div>
                  </div>
                </article>
              </div>
            </section>
            <section class="statement-section"><h2>数据范围</h2><p class="muted">{{ problem.constraints || '题目未提供额外限制。' }}</p></section>
          </div>
        </article>
      </template>
      <template #workspace>
        <section id="problem-workspace" class="workspace-card">
          <div class="workspace-header">
            <div><p class="page-kicker">竞赛提交</p><h2>编写并提交</h2></div>
          </div>
          <div class="code-workspace">
            <div class="code-toolbar code-toolbar-enhanced">
              <label class="select-field">
                <span>编程语言</span>
                <select :value="language" aria-label="选择编程语言" @change="selectLanguage">
                  <option v-for="item in problem.supportedLanguages" :key="item" :value="item">{{ languageLabel(item) }}</option>
                </select>
              </label>
              <span class="code-hint">{{ contest && contest.phase !== 'RUNNING' && contest.phase !== 'ENDED' ? '教师试做提交不会进入榜单。' : '竞赛内的提交会计入本场榜单。' }}</span>
            </div>
            <CodeEditor
              v-model="sourceCode"
              :language="language"
              :file-name="codeFileName(language)"
              :height="520"
              :status-text="'本地草稿会自动保存'"
              aria-label="竞赛提交代码编辑器"
              submit-shortcut-label="提交"
              reset-label="恢复模板"
              @submit="submit"
              @reset="resetTemplate"
            />
            <div class="code-submit-bar code-submit-bar-enhanced">
              <div class="submission-shortcut-copy">
                <strong>{{ languageLabel(language) }}</strong>
                <span>{{ contest && contest.phase !== 'RUNNING' && contest.phase !== 'ENDED' ? '提交后仅用于试做验证，不会进入榜单。' : '提交后成绩会计入竞赛榜单。' }}</span>
              </div>
              <button class="button button-primary" :disabled="submitting" @click="submit">{{ submitting ? '提交中...' : '提交代码' }}</button>
            </div>
          </div>
        </section>
      </template>
    </ProblemWorkspaceLayout>
  </div>
</template>

<style scoped>
.sample-stack {
  display: grid;
  gap: 16px;
}

.sample-card {
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  padding: 14px;
  background: var(--surface-soft);
}

.sample-card-title {
  margin-bottom: 11px;
  color: var(--text-strong);
  font-size: .78rem;
  font-weight: 700;
}

.public-samples-section {
  border-top: 1px solid var(--line);
  padding-top: 24px;
}
</style>
