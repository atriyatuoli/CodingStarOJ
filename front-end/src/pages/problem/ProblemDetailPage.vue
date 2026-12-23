<script setup lang="ts">
import { computed, defineAsyncComponent, nextTick, onBeforeUnmount, ref, watch } from 'vue';
import { RouterLink, useRoute, useRouter } from 'vue-router';
import { createSubmissionSender, favoriteProblem, getContestProblem, getProblem, getProblemPersonalStatus, unfavoriteProblem } from '../../api/client';
import { getPracticeEligibility } from '../../api/client';
import ModelPractice from '../../components/problem/ModelPractice.vue';
import practices from '../../components/problem/practices.json';
import AIInputsPanel from '../../components/ai/AIInputsPanel.vue';
import CodeEditor from '../../components/shared/CodeEditor.vue';
import ProblemWorkspaceLayout from '../../components/problem/ProblemWorkspaceLayout.vue';
import ProblemSelfRunPanel from '../../components/problem/ProblemSelfRunPanel.vue';
import ProblemSolutionsPanel from '../../components/problem/ProblemSolutionsPanel.vue';
import ProblemTestCasesPanel from '../../components/problem/ProblemTestCasesPanel.vue';
import { codeFileName, codeTemplates, languageLabel } from '../../editor/codeTemplates';
import { useAuthStore } from '../../stores/auth';
import type { Language, Problem } from '../../types';

const StatementRenderer = defineAsyncComponent(() => import('../../statement/StatementRenderer.vue'));

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();
const problem = ref<Problem | null>(null);
const language = ref<Language>('JAVA21');
const sourceCode = ref(codeTemplates.JAVA21);
const error = ref('');
const submitting = ref(false);
const draftStatus = ref('');
const personalStatusError = ref('');
const favoritePending = ref(false);
const workspaceTab = ref<'CODE' | 'TEST_CASES' | 'AI_INPUTS' | 'SOLUTIONS'>('CODE');
const workspace = ref<HTMLElement | null>(null);
const problemId = computed(() => String(route.params.id ?? ''));
/** 竞赛内提交时携带的竞赛 id，普通题目页为 null。 */
const contestId = computed(() => {
  const raw = Number(route.query.contestId);
  return Number.isInteger(raw) && raw > 0 ? raw : null;
});
type Practice = keyof typeof practices;
const coachKey = computed(() => {
  const current = problem.value;
  if (current && current.id === problemId.value && !current.archived && current.referenceReady
      && current.publicationStatus === 'PUBLISHED' && auth.user?.role === 'STUDENT'
      && route.query.contestId === undefined) return current.id;
});
const practice = computed(() => {
  const current = problem.value;
  if (!coachKey.value || !current || current.statementFormat !== 'MARKDOWN') return;
  return (Object.keys(practices) as Practice[]).find(name =>
    current.title === practices[name].title && current.statementContent === practices[name].statementContent);
});
const allowed = ref(false);
const unavailable = ref(false);
const practiceSample = ref<{ inputData: string; outputData: string }>();
const result = ref<{ stdin: string; stdout: string }>();
watch([coachKey, () => auth.user?.userId, () => auth.sessionRevision], ([key, userId], _, onCleanup) => {
  allowed.value = unavailable.value = false;
  practiceSample.value = result.value = undefined;
  if (!key || !userId) return;
  let current = true;
  let timer: number;
  const check = async () => {
    let ok = false;
    try {
      const permit = await getPracticeEligibility(key);
      ok = permit.allowed === true && permit.userId === userId;
    } catch { /* Deny practice while keeping the ordinary statement and self-run accessible. */ }
    if (!current) return;
    allowed.value = ok;
    unavailable.value = !ok;
    if (!ok) practiceSample.value = result.value = undefined;
    timer = window.setTimeout(check, 30000);
  };
  onCleanup(() => { current = false; window.clearTimeout(timer); });
  void check();
}, { immediate: true });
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


const publicationNotice = computed(() => String(route.query.published ?? '') === '1');
const isPublished = computed(() => problem.value?.publicationStatus === 'PUBLISHED');
const statusLabel = computed(() => {
  const current = problem.value;
  if (!current) return '';
  if (current.archived) return '已归档';
  if (current.publicationStatus === 'DRAFT' && current.referenceReady) return '待审核发布';
  if (current.publicationStatus === 'DRAFT') return '草稿';
  if (!current.referenceReady) return '已发布但未就绪';
  return '已发布';
});
const shortcutKey = computed(() => /Mac|iPhone|iPad/.test(navigator.platform) ? '⌘' : 'Ctrl');
let draftTimer: number | undefined;
function difficultyLabel(value: Problem['difficulty']) {
  return ({ UNSET: '未设置', EASY: '简单', MEDIUM: '中等', HARD: '困难' } as Record<string, string>)[value] ?? '未设置';
}


function draftKey(id: string, targetLanguage: Language) {
  return `codingstaroj.submission-draft.${encodeURIComponent(id)}.${targetLanguage}`;
}

function readDraft(id: string, targetLanguage: Language) {
  try {
    return window.localStorage.getItem(draftKey(id, targetLanguage));
  } catch {
    return null;
  }
}

function saveDraftNow(id: string, targetLanguage: Language, value: string) {
  if (!id) return;
  try {
    window.localStorage.setItem(draftKey(id, targetLanguage), value);
    draftStatus.value = '草稿已保存到本机';
  } catch {
    draftStatus.value = '浏览器未允许保存草稿';
  }
}

function scheduleDraftSave(value: string) {
  if (!problem.value) return;
  if (draftTimer !== undefined) window.clearTimeout(draftTimer);
  draftStatus.value = '正在保存草稿...';
  const id = problem.value.id;
  const targetLanguage = language.value;
  draftTimer = window.setTimeout(() => {
    saveDraftNow(id, targetLanguage, value);
    draftTimer = undefined;
  }, 450);
}

function initialCode(id: string, targetLanguage: Language) {
  const draft = readDraft(id, targetLanguage);
  if (draft !== null) {
    draftStatus.value = '已恢复本地草稿';
    return draft;
  }
  draftStatus.value = '草稿将自动保存到本机';
  return codeTemplates[targetLanguage];
}

watch(sourceCode, scheduleDraftSave);

watch([problemId, contestId], async ([id, currentContestId], previous, onCleanup) => {
  let current = true;
  onCleanup(() => { current = false; });
  if (problem.value) saveDraftNow(problem.value.id, language.value, sourceCode.value);
  if (!id) return;
  problem.value = null;
  workspaceTab.value = 'CODE';
  error.value = '';
  try {
    const loaded = currentContestId
      ? await getContestProblem(currentContestId, id)
      : await getProblem(id);
    if (!current) return;
    problem.value = loaded;
    language.value = problem.value.supportedLanguages[0] ?? 'JAVA21';
    sourceCode.value = initialCode(problem.value.id, language.value);
    const requestedWorkspace = String(route.query.workspace ?? '').toLowerCase();
    if (auth.isTeacher && !problem.value.archived
        && (!problem.value.referenceReady || requestedWorkspace === 'solutions' || requestedWorkspace === 'test-cases')) {
      workspaceTab.value = requestedWorkspace === 'solutions' ? 'SOLUTIONS' : 'TEST_CASES';
    }
  } catch (reason) {
    if (current) error.value = reason instanceof Error ? reason.message : '题目加载失败';
  }
}, { immediate: true });

async function refreshPersonalStatus() {
  if (!problem.value || !problem.value.personalStateAvailable) return;
  personalStatusError.value = '';
  try {
    const status = await getProblemPersonalStatus(problem.value.id);
    problem.value.favorite = status.favorite;
    problem.value.solved = status.solved;
    problem.value.personalStateAvailable = status.personalStateAvailable;
  } catch (reason) {
    personalStatusError.value = reason instanceof Error ? reason.message : '个人状态暂时无法加载';
  }
}

async function toggleFavorite() {
  if (!auth.isAuthenticated) { personalStatusError.value = '收藏题目需要先登录。'; return; }
  if (!problem.value || !problem.value.personalStateAvailable || favoritePending.value) return;
  favoritePending.value = true;
  personalStatusError.value = '';
  const before = problem.value.favorite;
  problem.value.favorite = !before;
  try {
    const status = before ? await unfavoriteProblem(problem.value.id) : await favoriteProblem(problem.value.id);
    problem.value.favorite = status.favorite;
    problem.value.solved = status.solved;
  } catch (reason) {
    problem.value.favorite = before;
    personalStatusError.value = reason instanceof Error ? reason.message : '收藏状态更新失败';
  } finally {
    favoritePending.value = false;
  }
}
function selectLanguage(event: Event) {
  if (!problem.value) return;
  saveDraftNow(problem.value.id, language.value, sourceCode.value);
  const nextLanguage = (event.target as HTMLSelectElement).value as Language;
  language.value = nextLanguage;
  sourceCode.value = initialCode(problem.value.id, nextLanguage);
  error.value = '';
}

function resetTemplate() {
  if (!problem.value) return;
  if (!window.confirm(`确定恢复 ${languageLabel(language.value)} 默认模板吗？当前本地草稿会被覆盖。`)) return;
  try {
    window.localStorage.removeItem(draftKey(problem.value.id, language.value));
  } catch {
    // Reset still works when local storage is unavailable.
  }
  sourceCode.value = codeTemplates[language.value];
  draftStatus.value = '已恢复默认模板';
}

const openReferenceEditor = async () => {
  workspaceTab.value = 'SOLUTIONS';
  await router.replace({ query: { ...route.query, workspace: 'solutions' } });
  await nextTick();
  workspace.value?.scrollTo({ top: 0 });
};

async function handleReferenceVerified() {
  if (!problem.value) return;
  try {
    problem.value = await getProblem(problem.value.id);
    await router.replace({ path: route.path, query: {} });
  } catch (reason) {
    error.value = reason instanceof Error ? reason.message : '题目状态刷新失败';
  }
}

const sendSubmission = createSubmissionSender();

async function submit() {
  if (!problem.value || problem.value.archived || submitting.value) return;
  if (!sourceCode.value.trim()) {
    error.value = '请先编写代码再提交。';
    return;
  }
  submitting.value = true;
  error.value = '';
  saveDraftNow(problem.value.id, language.value, sourceCode.value);
  try {
    const result = await sendSubmission(problem.value.id, language.value, sourceCode.value, contestId.value ?? undefined);
    if (contestId.value) {
      // 竞赛上下文回到榜单，避免把逐点评测信息暴露到普通提交详情流程里。
      await router.push(`/contests/${contestId.value}/leaderboard`);
    } else {
      await router.push(`/submissions/${result.submissionId}`);
    }
  } catch (reason) {
    error.value = reason instanceof Error ? reason.message : '提交失败，请稍后重试';
  } finally {
    submitting.value = false;
  }
}

onBeforeUnmount(() => {
  if (draftTimer !== undefined) window.clearTimeout(draftTimer);
  if (problem.value) saveDraftNow(problem.value.id, language.value, sourceCode.value);
});
</script>

<template>
  <div v-if="!problem" class="loading-state">{{ error || '正在加载题目...' }}</div>
  <div v-else class="page-stack problem-page">
    <div class="problem-breadcrumb"><RouterLink to="/">题库</RouterLink><span>/</span><span>{{ problem.id }}</span>
      <RouterLink v-if="coachKey && allowed" :to="{ path: '/coach', query: { problem: problem.id } }">问教练</RouterLink>
    </div>
    <div v-if="publicationNotice" class="alert alert-success publication-notice" role="status">
      题目已成功发布，现在可以开始提交代码。
    </div>

    <ProblemWorkspaceLayout>
      <template #statement>
        <article id="problem-statement" class="statement-card">
          <header class="statement-header">
            <div>
              <p class="page-kicker">题目 {{ problem.id }}</p>
              <h1>{{ problem.title }}</h1><div class="problem-meta-badges"><span :class="['difficulty-badge', `difficulty-${problem.difficulty.toLowerCase()}`]">{{ difficultyLabel(problem.difficulty) }}</span><span v-for="tag in problem.tags" :key="tag.code" class="knowledge-tag">{{ tag.displayName }}</span><span v-if="problem.tags.length === 0" class="muted">无标签</span></div>
            </div>
            <div class="problem-limits">
              <span><strong>{{ selectedLimits?.timeLimitMs }}</strong> ms</span>
              <span><strong>{{ selectedLimits?.memoryLimitMb }}</strong> MB</span>
            </div>
          </header>

          <div v-if="problem.archived" class="notice notice-muted">该题目已归档，仅保留题面和历史提交供查阅。</div>
          <div v-else-if="auth.isTeacher && !problem.referenceReady" class="notice notice-warning">当前题目尚未就绪。请先保存样例和正式测试数据，再验证标程。</div>

          <div class="problem-personal-toolbar"><span v-if="problem.personalStateAvailable && problem.solved" class="solved-badge">✓ 已解决</span><button type="button" :class="['favorite-button favorite-button-large', { active: problem.favorite }]" :disabled="favoritePending" @click="toggleFavorite">{{ problem.personalStateAvailable ? (problem.favorite ? '★ 已收藏' : '☆ 收藏题目') : '☆ 登录后收藏' }}</button><button v-if="personalStatusError && problem.personalStateAvailable" type="button" class="text-button" @click="refreshPersonalStatus">重试状态</button></div>
          <div v-if="personalStatusError" class="alert alert-error">{{ personalStatusError }}</div>
          <p v-if="practice && unavailable" class="muted">推导练习暂不可用，仍可阅读题目。</p>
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
            <StatementRenderer :source="problem.description" format="MARKDOWN" />
            <section class="statement-section"><h2>输入说明</h2><StatementRenderer :source="problem.inputDescription" format="MARKDOWN" /></section>
            <section class="statement-section"><h2>输出说明</h2><StatementRenderer :source="problem.outputDescription" format="MARKDOWN" /></section>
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
            <section class="statement-section"><h2>数据范围</h2><StatementRenderer :source="problem.constraints || '题目未提供额外限制。'" format="MARKDOWN" /></section>
          </div>
          <ModelPractice v-if="allowed && practice && auth.user" :key="problem.id + ':' + auth.user.userId"
            :problem-key="problem.id" :user-id="auth.user.userId" :practice="practice" :result="result"
            @load="sample => { workspaceTab = 'CODE'; practiceSample = { ...sample }; }" />
        </article>
      </template>
      <template #workspace>
        <section id="problem-workspace" ref="workspace" class="workspace-card">
          <div v-if="auth.isTeacher && workspaceTab !== 'CODE'" class="workspace-header">
            <div><p class="page-kicker">评测工作区</p><h2>{{ workspaceTab === 'SOLUTIONS' ? '标程验证' : workspaceTab === 'TEST_CASES' ? '测试数据' : 'AI 测试数据' }}</h2></div>
            <span v-if="isPublished && problem.referenceReady" class="ready-badge"><i />已发布</span>
            <span v-else-if="problem.referenceReady" class="draft-badge">待发布</span>
            <span v-else-if="auth.isTeacher && !problem.archived" class="draft-badge">草稿</span>
          </div>

          <div v-if="auth.isTeacher" class="workspace-tabs" role="tablist" aria-label="题目工作区">
            <button type="button" role="tab" :aria-selected="workspaceTab === 'CODE'" :class="{ active: workspaceTab === 'CODE' }" @click="workspaceTab = 'CODE'">提交代码</button>
            <button v-if="auth.isTeacher && !problem.archived" type="button" role="tab" :aria-selected="workspaceTab === 'SOLUTIONS'" :class="{ active: workspaceTab === 'SOLUTIONS' }" @click="workspaceTab = 'SOLUTIONS'">标程</button>
            <button v-if="auth.isTeacher" type="button" role="tab" :aria-selected="workspaceTab === 'TEST_CASES'" :class="{ active: workspaceTab === 'TEST_CASES' }" @click="workspaceTab = 'TEST_CASES'">测试数据</button>
            <button v-if="auth.isTeacher && !problem.archived && problem.referenceReady" type="button" role="tab" :aria-selected="workspaceTab === 'AI_INPUTS'" :class="{ active: workspaceTab === 'AI_INPUTS' }" @click="workspaceTab = 'AI_INPUTS'">AI 出题</button>
          </div>

          <div v-if="workspaceTab === 'CODE' || !auth.isTeacher" role="tabpanel" class="code-workspace">
            <div class="code-toolbar code-toolbar-enhanced language-toolbar">
              <label class="select-field">
                <span>编程语言</span>
                <select :value="language" aria-label="选择编程语言" @change="selectLanguage">
                  <option v-for="item in problem.supportedLanguages" :key="item" :value="item">{{ languageLabel(item) }}</option>
                </select>
              </label>
              <span v-if="problem.referenceReady" class="ready-badge"><i />已发布</span>
              <span v-else-if="auth.isTeacher && !problem.archived" class="draft-badge">草稿</span>
            </div>
            <div v-if="error" class="alert alert-error">{{ error }}</div>
            <CodeEditor
              v-model="sourceCode"
              :language="language"
              :file-name="codeFileName(language)"
              :disabled="problem.archived"
              :height="520"
              :status-text="draftStatus"
              aria-label="提交代码编辑器"
              submit-shortcut-label="提交"
              reset-label="恢复模板"
              @submit="submit"
              @reset="resetTemplate"
            />
            <ProblemSelfRunPanel
              :practice-sample="practiceSample" @compared="value => { if (allowed) result = value; }"
              :disabled="route.query.contestId !== undefined || problem.archived"
              :problem-key="problem.id" :language="language" :source-code="sourceCode" :samples="displaySamples"
            >
              <template #shortcut>
                <div class="submission-shortcut-copy">
                  <strong>{{ languageLabel(language) }}</strong>
                  <span>按 {{ shortcutKey }} + Enter 快速提交，按 Ctrl/⌘ + Space 手动触发补全。</span>
                </div>
              </template>
              <template #submit>
                <button class="button button-primary" :disabled="submitting || problem.archived" @click="submit">{{ problem.archived ? '题目已归档' : submitting ? '提交中...' : '提交代码' }}</button>
              </template>
            </ProblemSelfRunPanel>
          </div>
          <ProblemSolutionsPanel v-else-if="workspaceTab === 'SOLUTIONS'" :key="`solutions-${problem.id}`" :problem-id="problem.id" @verified="handleReferenceVerified" />
          <ProblemTestCasesPanel v-else-if="workspaceTab === 'TEST_CASES'" :key="`test-cases-${problem.id}`" :problem-id="problem.id" :archived="problem.archived" @continue-to-solution="openReferenceEditor" />
          <AIInputsPanel v-else-if="workspaceTab === 'AI_INPUTS'" :key="problem.id" :problem-id="problem.id" />
        </section>
      </template>
    </ProblemWorkspaceLayout>
  </div>
</template>
<style scoped>
.language-toolbar {
  flex-flow: row wrap;
  align-items: center;
  justify-content: space-between;
}

.language-toolbar .select-field {
  width: auto;
}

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
