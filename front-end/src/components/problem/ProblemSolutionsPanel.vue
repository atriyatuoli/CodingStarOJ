<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { createEvaluationChangeSender, listProblemSolutions, saveProblemSolution } from '../../api/client';
import { useProblemEvaluationChange } from '../../composables/useProblemEvaluationChange';
import ProblemEvaluationProgress from './ProblemEvaluationProgress.vue';
import { codeFileName, codeTemplates, languageLabel } from '../../editor/codeTemplates';
import { judgingLanguages } from '../../types';
import type { Language, ProblemSolution, SaveProblemSolutionRequest } from '../../types';
import CodeEditor from '../shared/CodeEditor.vue';

const props = defineProps<{ problemId: string }>();
const emit = defineEmits<{ verified: [solution: ProblemSolution] }>();

const solutions = ref<ProblemSolution[]>([]);
const language = ref<Language>('JAVA21');
const sourceCode = ref(codeTemplates.JAVA21);
const loading = ref(false);
const saving = ref(false);
const error = ref('');
const message = ref('');
const draftStatus = ref('');
type VerificationState = 'IDLE' | 'RUNNING' | 'PASSED' | 'FAILED';
const verificationState = ref<VerificationState>('IDLE');
let draftTimer: number | undefined;
const sendChange = createEvaluationChangeSender();
const { operation, unavailable, blocked, resuming, accept, refresh, resume } = useProblemEvaluationChange(() => props.problemId, async () => {
  solutions.value = await listProblemSolutions(props.problemId);
});

function draftKey(targetLanguage: Language) {
  return `codingstaroj.solution-draft.${encodeURIComponent(props.problemId)}.${targetLanguage}`;
}

function readDraft(targetLanguage: Language) {
  try {
    return window.localStorage.getItem(draftKey(targetLanguage));
  } catch {
    return null;
  }
}

function saveDraftNow(targetLanguage: Language, value: string) {
  try {
    window.localStorage.setItem(draftKey(targetLanguage), value);
    draftStatus.value = '标程草稿已保存到本机';
  } catch {
    draftStatus.value = '浏览器未允许保存草稿';
  }
}

function scheduleDraftSave(value: string) {
  if (draftTimer !== undefined) window.clearTimeout(draftTimer);
  draftStatus.value = '正在保存标程草稿...';
  const targetLanguage = language.value;
  draftTimer = window.setTimeout(() => {
    saveDraftNow(targetLanguage, value);
    draftTimer = undefined;
  }, 450);
}

function activeSolution(targetLanguage: Language) {
  return solutions.value.find((item) => item.language === targetLanguage && item.active);
}

function loadLanguageSource(targetLanguage: Language) {
  const active = activeSolution(targetLanguage);
  const draft = readDraft(targetLanguage);
  if (draft !== null && draft !== active?.sourceCode) {
    sourceCode.value = draft;
    verificationState.value = 'IDLE';
    draftStatus.value = '已恢复未保存的标程草稿';
    return;
  }
  if (active) {
    sourceCode.value = active.sourceCode;
    verificationState.value = 'PASSED';
    draftStatus.value = '当前为已验证版本';
    return;
  }
  sourceCode.value = draft ?? codeTemplates[targetLanguage];
  verificationState.value = 'IDLE';
  draftStatus.value = draft === null ? '标程草稿将自动保存到本机' : '已恢复本地草稿';
}

async function load() {
  loading.value = true;
  error.value = '';
  message.value = '';
  try {
    solutions.value = await listProblemSolutions(props.problemId);
    const active = solutions.value.find((item) => item.active);
    language.value = active?.language ?? 'JAVA21';
    loadLanguageSource(language.value);
  } catch (reason) {
    error.value = reason instanceof Error ? reason.message : '标程列表加载失败';
  } finally {
    loading.value = false;
  }
}

watch(() => props.problemId, () => {
  sourceCode.value = codeTemplates[language.value];
  void load();
});
watch(sourceCode, scheduleDraftSave);
onMounted(() => void load());

function selectLanguage(event: Event) {
  saveDraftNow(language.value, sourceCode.value);
  language.value = (event.target as HTMLSelectElement).value as Language;
  error.value = '';
  message.value = '';
  loadLanguageSource(language.value);
}

function handleEditorChange() {
  if (verificationState.value !== 'RUNNING') verificationState.value = 'IDLE';
  message.value = '';
}

function resetSource() {
  const active = activeSolution(language.value);
  const targetName = active ? '已验证版本' : '默认模板';
  if (!window.confirm(`确定恢复 ${languageLabel(language.value)} 的${targetName}吗？当前本地草稿会被覆盖。`)) return;
  sourceCode.value = active?.sourceCode ?? codeTemplates[language.value];
  verificationState.value = active ? 'PASSED' : 'IDLE';
  saveDraftNow(language.value, sourceCode.value);
  message.value = `已恢复${targetName}。`;
}

function verificationText() {
  if (verificationState.value === 'RUNNING') return '验证中';
  if (verificationState.value === 'PASSED') return '已通过';
  if (verificationState.value === 'FAILED') return '验证失败';
  return '待验证';
}

async function save() {
  if (saving.value || blocked.value) return;
  if (!sourceCode.value.trim()) {
    error.value = '请先填写标程代码。';
    return;
  }
  const payload: SaveProblemSolutionRequest = { language: language.value, sourceCode: sourceCode.value };
  saving.value = true;
  error.value = '';
  message.value = '';
  verificationState.value = 'RUNNING';
  saveDraftNow(language.value, sourceCode.value);
  try {
    const saved = await sendChange(JSON.stringify([props.problemId, payload]), (operationId) => saveProblemSolution(props.problemId, { ...payload, operationId }));
    accept(saved.operation);
    solutions.value = await listProblemSolutions(props.problemId);
    verificationState.value = 'PASSED';
    draftStatus.value = '当前代码已通过验证';
    message.value = `${languageLabel(saved.language)} v${saved.version} 已通过验证，${saved.operation?.effective ? '已生效。' : '等待相关重测受理后生效。'}`;
    if (saved.operation?.effective) emit('verified', saved);
  } catch (reason) {
    verificationState.value = 'FAILED';
    error.value = reason instanceof Error ? reason.message : '标程保存失败';
    void refresh();
  } finally {
    saving.value = false;
  }
}

onBeforeUnmount(() => {
  if (draftTimer !== undefined) window.clearTimeout(draftTimer);
  saveDraftNow(language.value, sourceCode.value);
});
</script>

<template>
  <div class="solution-workspace">
    <div class="workspace-subhead"><div><h3>标程验证</h3><p>标程必须通过样例和正式测试点，输出须与已保存的预期结果一致。</p></div><span class="workflow-step">步骤 3 / 3</span></div>
    <div class="solution-toolbar solution-toolbar-enhanced">
      <label class="select-field">
        <span>标程语言</span>
        <select :value="language" aria-label="选择标程语言" @change="selectLanguage">
          <option v-for="item in judgingLanguages" :key="item" :value="item">{{ languageLabel(item) }}</option>
        </select>
      </label>
      <span class="code-hint"><template v-if="language === 'JAVA21' || language === 'CPP17'">可使用 OJ 模板补全；</template>按 Ctrl/⌘ + Enter 保存并验证</span>
      <button class="button button-primary" :disabled="saving || loading || blocked" @click="save">{{ saving ? '编译并验证中...' : '保存并验证标程' }}</button>
    </div>
    <div v-if="error" class="alert alert-error">{{ error }}</div>
    <div v-if="message" class="alert alert-success">{{ message }}</div>
    <ProblemEvaluationProgress :operation="operation" :unavailable="unavailable" :resuming="resuming" @resume="resume" @refresh="refresh" />
    <div class="solution-verification" aria-live="polite"><div><span>编译标程</span><strong :class="`verification-${verificationState.toLowerCase()}`">{{ verificationText() }}</strong></div><div><span>校验样例</span><strong :class="`verification-${verificationState.toLowerCase()}`">{{ verificationText() }}</strong></div><div><span>校验正式测试数据</span><strong :class="`verification-${verificationState.toLowerCase()}`">{{ verificationText() }}</strong></div></div>
    <p v-if="loading" class="loading-state">正在加载标程...</p>
    <CodeEditor
      v-else
      v-model="sourceCode"
      :language="language"
      :file-name="codeFileName(language)"
      :disabled="saving"
      :height="470"
      :status-text="draftStatus"
      aria-label="标程代码编辑器"
      submit-shortcut-label="保存并验证"
      :reset-label="activeSolution(language) ? '恢复已验证版本' : '恢复模板'"
      @change="handleEditorChange"
      @submit="save"
      @reset="resetSource"
    />

    <section class="solution-history">
      <div class="panel-toolbar panel-toolbar-compact"><div><h3>标程版本</h3><p>每种语言只会启用最近一次通过验证的版本</p></div><span class="panel-count">{{ solutions.length }} 个版本</span></div>
      <div v-if="!solutions.length" class="empty-state"><strong>还没有标程</strong><span>验证第一份标程后，题目可进入发布流程。</span></div>
      <article v-for="solution in solutions" :key="solution.id" class="solution-entry">
        <div class="solution-entry-head"><div><strong>{{ languageLabel(solution.language) }} v{{ solution.version }}</strong><span v-if="solution.active" class="ready-badge"><i />当前启用</span></div><time>{{ new Date(solution.updatedAt).toLocaleString('zh-CN', { hour12: false }) }}</time></div>
        <pre class="solution-preview">{{ solution.sourceCode }}</pre>
      </article>
    </section>
  </div>
</template>
