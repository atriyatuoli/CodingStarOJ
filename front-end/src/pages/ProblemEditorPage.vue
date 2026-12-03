<script setup lang="ts">
import { computed, defineAsyncComponent, onBeforeUnmount, reactive, ref, watch } from 'vue';
import { onBeforeRouteLeave, RouterLink, useRoute, useRouter } from 'vue-router';
import { createProblem, getManagedProblem, updateProblem, updateProblemMetadata } from '../api/client';
import { useAuthStore } from '../stores/auth';
import { useAiHealthStore } from '../stores/aiHealth';
import { useProblemTagCatalogStore } from '../stores/problemTagCatalog';
import type { Language, ProblemDifficulty, ProblemStatementFormat, SaveProblemRequest } from '../types';

const StatementRenderer = defineAsyncComponent(() => import('../statement/StatementRenderer.vue'));

const route = useRoute();
const router = useRouter();
const aiHealth = useAiHealthStore();
const session = useAuthStore();
const catalog = useProblemTagCatalogStore();
const problemId = computed(() => typeof route.params.id === 'string' ? route.params.id : '');
const isEditing = computed(() => Boolean(problemId.value));
const fileInput = ref<HTMLInputElement | null>(null);
const importing = ref(false);
let editorRevision = 0;
const selectedTagCodes = ref<string[]>([]);
const difficulty = ref<ProblemDifficulty>('UNSET');

const form = reactive<SaveProblemRequest>({
  problemKey: '',
  title: '',
  statementFormat: 'PLAIN',
  statementContent: '',
  description: '',
  inputDescription: '',
  outputDescription: '',
  sampleInput: '',
  sampleOutput: '',
  constraints: '',
  timeLimitMs: 1000,
  memoryLimitMb: 256,
  supportedLanguages: ['JAVA21', 'CPP17']
});
const archived = ref(false);
const referenceReady = ref(false);
const publicationStatus = ref<'DRAFT' | 'PUBLISHED'>('PUBLISHED');
const loading = ref(false);
const saving = ref(false);
const error = ref('');
const message = ref('');
const initialSnapshot = ref('');

const dirty = computed(() => initialSnapshot.value !== '' && snapshot() !== initialSnapshot.value);
const richSourceEnabled = computed(() => form.statementFormat !== 'PLAIN' || Boolean(form.statementContent.trim()));
const previewSource = computed(() => form.statementContent.trim() || [
  `# ${form.title || '未命名题目'}`,
  '',
  form.description || '暂无题目描述。',
  '',
  '## 输入说明',
  '',
  form.inputDescription || '暂无输入说明。',
  '',
  '## 输出说明',
  '',
  form.outputDescription || '暂无输出说明。',
  '',
  '## 样例',
  '',
  '```text',
  form.sampleInput || '（无输入）',
  '```',
  '',
  '```text',
  form.sampleOutput || '暂无样例输出。',
  '```',
  '',
  '## 数据范围',
  '',
  form.constraints || '暂无约束说明。'
].join('\n'));
const previewFormat = computed<ProblemStatementFormat>(() => form.statementContent.trim() ? form.statementFormat : 'MARKDOWN');

function snapshot() {
  return JSON.stringify({ ...form, difficulty: difficulty.value, tagCodes: [...selectedTagCodes.value].sort(), supportedLanguages: [...form.supportedLanguages].sort() });
}

function resetForm() {
  Object.assign(form, {
    problemKey: '', title: '', statementFormat: 'PLAIN' as ProblemStatementFormat, statementContent: '',
    description: '', inputDescription: '', outputDescription: '', sampleInput: '', sampleOutput: '',
    constraints: '', timeLimitMs: 1000, memoryLimitMb: 256,
    supportedLanguages: ['JAVA21', 'CPP17'] as Language[]
  });
  archived.value = false;
  referenceReady.value = false;
  publicationStatus.value = 'PUBLISHED';
  difficulty.value = 'UNSET';
  selectedTagCodes.value = [];
  initialSnapshot.value = snapshot();
}

const load = async () => {
  const revision = ++editorRevision;
  saving.value = false;
  resetForm();
  error.value = '';
  message.value = '';
  loading.value = false;
  if (!session.isTeacher) {
    initialSnapshot.value = '';
    return;
  }
  if (!isEditing.value) {
    return;
  }
  initialSnapshot.value = '';
  loading.value = true;
  try {
    const problem = await getManagedProblem(problemId.value);
    if (revision !== editorRevision) return;
    Object.assign(form, {
      problemKey: problem.id,
      title: problem.title,
      statementFormat: problem.statementFormat ?? 'PLAIN',
      statementContent: problem.statementContent ?? '',
      description: problem.description,
      inputDescription: problem.inputDescription,
      outputDescription: problem.outputDescription,
      sampleInput: problem.sampleInput,
      sampleOutput: problem.sampleOutput,
      constraints: problem.constraints,
      timeLimitMs: problem.timeLimitMs,
      memoryLimitMb: problem.memoryLimitMb,
      supportedLanguages: [...problem.supportedLanguages]
    });
    archived.value = problem.archived;
    referenceReady.value = problem.referenceReady;
    publicationStatus.value = problem.publicationStatus;
    difficulty.value = problem.difficulty ?? 'UNSET';
    selectedTagCodes.value = (problem.tags ?? []).map((tag) => tag.code);
    initialSnapshot.value = snapshot();
  } catch (reason) {
    if (revision !== editorRevision) return;
    error.value = reason instanceof Error ? reason.message : '题目加载失败';
  } finally {
    if (revision === editorRevision) loading.value = false;
  }
};

function toggleLanguage(language: Language) {
  form.supportedLanguages = form.supportedLanguages.includes(language)
    ? form.supportedLanguages.filter((item) => item !== language)
    : [...form.supportedLanguages, language];
}

function normalizeImportedText(value: string) {
  return value.replace(/\r\n?/g, '\n').replace(/^\uFEFF/, '');
}

function headingSection(source: string, names: string[]) {
  const lines = source.split('\n');
  const wanted = new RegExp(`^(?:#{1,6}\\s*)?(?:${names.join('|')})\\s*[:：]?\\s*$`, 'i');
  let start = -1;
  for (let index = 0; index < lines.length; index += 1) {
    const line = lines[index].trim().replace(/^#{1,6}\s+/, '').replace(/^\\(?:sub)*section\*?\{([^}]*)\}$/, '$1').trim();
    if (wanted.test(line)) {
      start = index + 1;
      break;
    }
  }
  if (start < 0) return '';
  const result: string[] = [];
  for (let index = start; index < lines.length; index += 1) {
    if (/^#{1,6}\s+/.test(lines[index].trim()) || /^\\(?:sub)*section\*?\{/.test(lines[index].trim())) break;
    result.push(lines[index]);
  }
  return result.join('\n').trim();
}

function firstTitle(source: string) {
  const markdown = source.match(/^#\s+(.+)$/m)?.[1];
  const latex = source.match(/\\title\{([^}]*)\}/i)?.[1];
  return (markdown || latex || '').trim();
}

function codeBlocks(source: string) {
  const fenced = [...source.matchAll(/```[^\n]*\n([\s\S]*?)```/g)].map((match) => match[1].trim());
  const latex = [...source.matchAll(
    /\\begin\{(?:verbatim|lstlisting|minted)\}(?:\[[^\]]*\]|\{[^}]*\})?([\s\S]*?)\\end\{(?:verbatim|lstlisting|minted)\}/gi
  )].map((match) => match[1].trim());
  return [...fenced, ...latex];
}

function introductoryDescription(source: string) {
  const normalized = source
    .replace(/%[^\n]*/g, '')
    .replace(/\\documentclass(?:\[[^\]]*\])?\{[^}]*\}/g, '')
    .replace(/\\usepackage(?:\[[^\]]*\])?\{[^}]*\}/g, '')
    .replace(/\\title\{[^}]*\}|\\author\{[^}]*\}|\\date\{[^}]*\}|\\maketitle/g, '')
    .replace(/\\begin\{document\}|\\end\{document\}/g, '')
    .replace(/^#\s+.+$/m, '');
  const beforeFirstSection = normalized.split(/^(?:#{2,6}\s+|\\(?:sub)*section\*?\{)/m)[0];
  return beforeFirstSection
    .replace(/\\textbf\{([^}]*)\}/g, '$1')
    .replace(/\\emph\{([^}]*)\}/g, '$1')
    .replace(/\n{3,}/g, '\n\n')
    .trim();
}

function applyImportedMetadata(source: string) {
  const normalized = normalizeImportedText(source);
  const title = firstTitle(normalized);
  const description = headingSection(normalized, ['题目描述', '问题描述', 'description', 'problem statement'])
    || introductoryDescription(normalized);
  const input = headingSection(normalized, ['输入', '输入说明', 'input', 'input format']);
  const output = headingSection(normalized, ['输出', '输出说明', 'output', 'output format']);
  const constraints = headingSection(normalized, ['数据范围', '约束', 'constraints', 'limits']);
  const blocks = codeBlocks(normalized);

  if (!form.title.trim() && title) form.title = title;
  if (!form.description.trim() && description) form.description = description;
  if (!form.inputDescription.trim() && input) form.inputDescription = input;
  if (!form.outputDescription.trim() && output) form.outputDescription = output;
  if (!form.constraints.trim() && constraints) form.constraints = constraints;
  if (!form.sampleInput.trim() && blocks[0]) form.sampleInput = blocks[0];
  if (!form.sampleOutput.trim() && blocks[1]) form.sampleOutput = blocks[1];
}

function openImportDialog() {
  fileInput.value?.click();
}

async function importStatementFile(event: Event) {
  const file = (event.target as HTMLInputElement).files?.[0];
  if (!file) return;
  importing.value = true;
  error.value = '';
  message.value = '';
  try {
    if (file.size > 512 * 1024) throw new Error('题面文件不能超过 512 KB。');
    const content = normalizeImportedText(await file.text());
    const extension = file.name.toLowerCase().split('.').pop();
    if (!extension || !['md', 'markdown', 'tex', 'latex'].includes(extension)) {
      throw new Error('仅支持 .md、.markdown、.tex 和 .latex 题面文件。');
    }
    form.statementFormat = extension === 'tex' || extension === 'latex' ? 'LATEX' : 'MARKDOWN';
    form.statementContent = content;
    applyImportedMetadata(content);
    message.value = `已导入 ${file.name}，请在右侧预览中检查公式、代码块和样例。`;
  } catch (reason) {
    error.value = reason instanceof Error ? reason.message : '题面文件导入失败';
  } finally {
    importing.value = false;
    (event.target as HTMLInputElement).value = '';
  }
}

function generateMarkdownFromFields() {
  form.statementFormat = 'MARKDOWN';
  form.statementContent = [
    `# ${form.title || '未命名题目'}`,
    '',
    form.description,
    '',
    '## 输入说明',
    '',
    form.inputDescription,
    '',
    '## 输出说明',
    '',
    form.outputDescription,
    '',
    '## 样例',
    '',
    '```text',
    form.sampleInput || '（无输入）',
    '```',
    '',
    '```text',
    form.sampleOutput,
    '```',
    '',
    '## 数据范围',
    '',
    form.constraints
  ].join('\n');
  message.value = '已根据结构化字段生成 Markdown 题面。';
}

const tagGroups = computed(() => ['ALGORITHM', 'DATA_STRUCTURE', 'TECHNIQUE', 'SYNTAX'].map((category) => ({
  category,
  tags: catalog.tags.filter((tag) => tag.category === category)
})).filter(group => group.tags.length));

function categoryLabel(category: string) {
  return ({ ALGORITHM: '算法', DATA_STRUCTURE: '数据结构', TECHNIQUE: '解题技巧', SYNTAX: '语言 / 语法' } as Record<string, string>)[category] ?? category;
}

function toggleTag(code: string) {
  selectedTagCodes.value = selectedTagCodes.value.includes(code)
    ? selectedTagCodes.value.filter((item) => item !== code)
    : [...selectedTagCodes.value, code];
}
function validate() {
  if (!form.title.trim()) return '请填写题目标题。';
  if (!form.description.trim()) return '请填写题目描述。';
  if (!form.inputDescription.trim()) return '请填写输入说明。';
  if (!form.outputDescription.trim()) return '请填写输出说明。';
  if (!form.sampleOutput.trim()) return '请填写样例输出；样例输入可以为空。';
  if (form.statementFormat !== 'PLAIN' && !form.statementContent.trim()) return 'Markdown/LaTeX 题面内容不能为空。';
  if (new TextEncoder().encode(form.statementContent).length > 300_000) return '题面源码不能超过 300 KB。';
  if (form.timeLimitMs < 100 || form.timeLimitMs > 60000) return '时间限制需在 100 到 60000 ms 之间。';
  if (form.memoryLimitMb < 16 || form.memoryLimitMb > 2048) return '内存限制需在 16 到 2048 MB 之间。';
  if (form.supportedLanguages.length === 0) return '请至少选择一种语言。';
  return '';
}

async function save() {
  if (!initialSnapshot.value || saving.value) return;
  const revision = editorRevision;
  const validationError = validate();
  if (validationError) {
    error.value = validationError;
    return;
  }
  saving.value = true;
  error.value = '';
  message.value = '';
  const payload: SaveProblemRequest = {
    ...form,
    problemKey: undefined,
    title: form.title.trim(),
    statementContent: normalizeImportedText(form.statementContent),
    description: form.description.trim(),
    inputDescription: form.inputDescription.trim(),
    outputDescription: form.outputDescription.trim(),
    constraints: form.constraints.trim(),
    supportedLanguages: [...form.supportedLanguages]
  };
  try {
    const saved = isEditing.value
      ? await updateProblem(problemId.value, payload)
      : await createProblem(payload);
    if (revision !== editorRevision) return;
    Object.assign(form, payload, { problemKey: saved.id });
    const metadata = await updateProblemMetadata(saved.id, { difficulty: difficulty.value, tagCodes: [...selectedTagCodes.value] });
    if (revision !== editorRevision) return;
    difficulty.value = metadata.difficulty;
    selectedTagCodes.value = metadata.tags.map((tag) => tag.code);
    archived.value = saved.archived;
    referenceReady.value = saved.referenceReady;
    publicationStatus.value = saved.publicationStatus;
    initialSnapshot.value = snapshot();
    message.value = '题面已保存。下一步可以验证标程。';
    if (!isEditing.value) await router.replace(`/admin/problems/${saved.id}/edit`);
  } catch (reason) {
    if (revision !== editorRevision) return;
    error.value = reason instanceof Error ? reason.message : '题目保存失败';
  } finally {
    if (revision === editorRevision) saving.value = false;
  }
}

watch(isEditing, (editing) => {
  if (!editing) void aiHealth.checkAiHealth();
}, { immediate: true });
watch(() => session.sessionRevision, () => {
  if (session.isTeacher) void catalog.load();
}, { immediate: true });
watch([problemId, () => session.sessionRevision], load, { immediate: true });
onBeforeRouteLeave(() => {
  if (!dirty.value || saving.value) return true;
  return window.confirm('题面还有未保存的修改，确定要离开吗？');
});
onBeforeUnmount(() => {
  editorRevision++;
  if (fileInput.value) fileInput.value.value = '';
});
</script>

<template>
  <div class="page-stack editor-page">
    <header class="editor-page-header">
      <div><RouterLink to="/admin/problems" class="back-link">← 返回题目管理</RouterLink><p class="page-kicker">题目编辑器</p><div class="editor-title-line"><h1>{{ isEditing ? '编辑题目' : '新建题目' }}</h1><span v-if="archived" class="state-archived">已归档</span><span v-else-if="publicationStatus === 'PUBLISHED'" class="state-active">{{ referenceReady ? '已发布' : '已发布但未就绪' }}</span><span v-else-if="referenceReady" class="state-draft">待审核发布</span><span v-else class="state-draft">草稿</span></div><p class="page-subtitle">支持 Markdown、LaTeX 公式、代码块和实时题面预览。</p></div>
      <div class="header-actions-inline"><RouterLink to="/admin/problems" class="button button-secondary">取消</RouterLink><button type="button" class="button button-primary" :disabled="saving || !initialSnapshot" @click="save">{{ saving ? '保存中...' : '保存题面' }}</button></div>
    </header>

    <div v-if="error" class="alert alert-error">{{ error }}</div>
    <div v-if="message" class="alert alert-success">{{ message }}</div>
    <div v-if="loading" class="loading-state">正在加载题目...</div>

    <button v-else-if="!initialSnapshot && session.isTeacher" type="button" class="button button-secondary" @click="load">重试题目</button>
    <form v-else-if="initialSnapshot" class="editor-layout" @submit.prevent="save">
      <div class="editor-form">
        <section class="content-panel editor-section"><div class="section-number">01</div><div class="editor-section-content"><div class="section-heading"><h2>基本信息</h2><p>题目的唯一编号和展示名称。</p></div><div class="form-grid form-grid-identity"><label class="form-field"><span>题目编号</span><input :value="form.problemKey" readonly placeholder="保存后自动分配" /></label><label class="form-field"><span>题目标题</span><input v-model="form.title" maxlength="255" required placeholder="两数之和" /></label></div></div></section>
        <section class="content-panel editor-section"><div class="section-number">02</div><div class="editor-section-content"><div class="section-heading"><h2>难度与知识点</h2><p>难度和标签独立，标签可以为空，之后可以继续编辑。</p></div><div class="metadata-editor"><label class="form-field"><span>题目难度</span><select v-model="difficulty"><option value="UNSET">未设置</option><option value="EASY">简单</option><option value="MEDIUM">中等</option><option value="HARD">困难</option></select></label><div class="tag-editor">
          <p v-if="catalog.status === 'loading'" role="status">正在加载知识点…</p>
          <p v-else-if="catalog.status === 'error'" role="alert">
            {{ catalog.error }} <button type="button" @click="catalog.load()">重试知识点</button>
          </p>
          <p v-else-if="!catalog.tags.length" class="muted">暂无可选知识点</p>
          <p v-if="catalog.status !== 'ready' && selectedTagCodes.length" class="muted">已选知识点：{{ selectedTagCodes.join('、') }}</p>
          <div v-for="group in tagGroups" :key="group.category" class="tag-editor-group"><strong>{{ categoryLabel(group.category) }}</strong><div class="tag-choice-grid"><label v-for="tag in group.tags" :key="tag.code" class="tag-choice"><input type="checkbox" :checked="selectedTagCodes.includes(tag.code)" @change="toggleTag(tag.code)" /><span>{{ tag.displayName }}</span></label></div></div><p v-if="selectedTagCodes.length === 0" class="muted">暂未设置知识点标签，保存后可以随时补充。</p></div></div></div></section>
        <section class="content-panel editor-section"><div class="section-number">03</div><div class="editor-section-content"><div class="section-heading"><h2>评测配置</h2><p>限制越明确，评测结果越稳定。</p></div><div class="form-grid form-grid-limits"><label class="form-field"><span>时间限制 <small>毫秒</small></span><input v-model.number="form.timeLimitMs" type="number" min="100" max="60000" step="100" required /></label><label class="form-field"><span>内存限制 <small>MB</small></span><input v-model.number="form.memoryLimitMb" type="number" min="16" max="2048" step="16" required /></label><fieldset class="form-fieldset"><legend>支持语言</legend><div class="language-options"><label><input type="checkbox" :checked="form.supportedLanguages.includes('JAVA21')" @change="toggleLanguage('JAVA21')" /><span>Java 21</span></label><label><input type="checkbox" :checked="form.supportedLanguages.includes('CPP17')" @change="toggleLanguage('CPP17')" /><span>C++17</span></label></div></fieldset></div></div></section>

        <section class="content-panel editor-section rich-statement-authoring"><div class="section-number">04</div><div class="editor-section-content"><div class="section-heading"><h2>格式化题面</h2><p>导入 Markdown 或 LaTeX 文件，保存后学生端会安全渲染公式、表格和代码块。</p></div><div class="statement-source-toolbar"><label class="select-field"><span>题面格式</span><select v-model="form.statementFormat" aria-label="选择题面格式"><option value="PLAIN">普通文本</option><option value="MARKDOWN">Markdown + LaTeX</option><option value="LATEX">LaTeX 文档</option></select></label><div class="statement-import-actions"><input ref="fileInput" class="sr-only" type="file" accept=".md,.markdown,.tex,.latex,text/markdown,text/x-tex" @change="importStatementFile" /><button type="button" class="button button-secondary" :disabled="importing" @click="openImportDialog">{{ importing ? '导入中...' : '导入 .md / .tex' }}</button><button type="button" class="text-button" @click="generateMarkdownFromFields">从字段生成 Markdown</button></div></div><div v-if="richSourceEnabled" class="statement-source-grid"><label class="form-field"><span>题面源码 <small>{{ form.statementFormat === 'LATEX' ? '支持公式、section、verbatim/lstlisting' : '支持标题、列表、表格、代码块和 $公式$' }}</small></span><textarea v-model="form.statementContent" rows="21" spellcheck="false" placeholder="# 题目标题\n\n题目描述..." /></label><div class="statement-live-preview"><div class="preview-mini-head"><span>实时渲染预览</span><span class="mono">{{ form.statementFormat }}</span></div><StatementRenderer :source="form.statementContent" :format="form.statementFormat" compact /></div></div><div v-else class="statement-import-empty"><strong>当前使用结构化题面</strong><span>可以导入 Markdown/LaTeX 文件，或点击“从字段生成 Markdown”开始编辑。</span></div></div></section>

        <section class="content-panel editor-section"><div class="section-number">05</div><div class="editor-section-content"><div class="section-heading"><h2>判题元数据</h2><p>这些字段用于标程验证、样例判题和 AI 测试数据生成。</p></div><div class="editor-text-stack"><label class="form-field"><span>题目描述</span><textarea v-model="form.description" rows="7" required placeholder="说明题目需要解决的问题。" /></label><div class="form-grid form-grid-copy"><label class="form-field"><span>输入说明</span><textarea v-model="form.inputDescription" rows="6" required placeholder="说明输入格式。" /></label><label class="form-field"><span>输出说明</span><textarea v-model="form.outputDescription" rows="6" required placeholder="说明输出格式。" /></label></div><label class="form-field"><span>数据范围与约束 <small>可选</small></span><textarea v-model="form.constraints" rows="5" placeholder="例如：1 ≤ n ≤ 10^5。" /></label></div></div></section>
        <section class="content-panel editor-section"><div class="section-number">06</div><div class="editor-section-content"><div class="section-heading"><h2>样例</h2><p>样例输入可以为空，样例输出必须填写。</p></div><div class="form-grid form-grid-copy"><label class="form-field code-field"><span>样例输入 <small>可为空</small></span><textarea v-model="form.sampleInput" rows="8" spellcheck="false" placeholder="无输入的题目可留空" /></label><label class="form-field code-field"><span>样例输出 <small>必填</small></span><textarea v-model="form.sampleOutput" rows="8" spellcheck="false" required placeholder="标程必须输出与这里等价的结果" /></label></div></div></section>
      </div>

      <aside class="preview-panel"><div class="preview-panel-head"><span>题面预览</span><span class="mono">{{ form.problemKey || '保存后自动分配' }}</span></div><article class="preview-statement"><p class="page-kicker">{{ form.problemKey || '题目编号' }}</p><h2>{{ form.title || '未命名题目' }}</h2><div class="problem-limits"><span><strong>{{ form.timeLimitMs || 0 }}</strong> ms</span><span><strong>{{ form.memoryLimitMb || 0 }}</strong> MB</span></div><StatementRenderer :source="previewSource" :format="previewFormat" compact /></article></aside>
    </form>
  </div>
</template>
