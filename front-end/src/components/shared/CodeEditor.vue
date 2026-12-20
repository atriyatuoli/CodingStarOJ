<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import type * as Monaco from 'monaco-editor';
import type { Language } from '../../types';
import { codeFileName, languageLabel, monacoLanguage } from '../../editor/codeTemplates';
import { loadMonaco, type MonacoApi } from '../../editor/monaco';

type EditorTheme = 'dark' | 'light';

interface EditorPreferences {
  theme: EditorTheme;
  fontSize: number;
  minimap: boolean;
  wordWrap: boolean;
}

const props = withDefaults(defineProps<{
  modelValue: string;
  language: Language;
  fileName?: string;
  ariaLabel?: string;
  disabled?: boolean;
  height?: number;
  statusText?: string;
  submitShortcutLabel?: string;
  resetLabel?: string;
}>(), {
  fileName: '',
  ariaLabel: '代码编辑器',
  disabled: false,
  height: 500,
  statusText: '',
  submitShortcutLabel: '提交',
  resetLabel: '恢复模板'
});

const emit = defineEmits<{
  'update:modelValue': [value: string];
  change: [value: string];
  submit: [];
  reset: [];
}>();

const PREFERENCE_KEY = 'codingstaroj.editor.preferences.v1';
const editorHost = ref<HTMLDivElement | null>(null);
const loading = ref(true);
const loadError = ref('');
const cursorLine = ref(1);
const cursorColumn = ref(1);
const lineCount = ref(1);
const characterCount = ref(props.modelValue.length);
const isFullscreen = ref(false);
const feedback = ref('');
const preferences = ref<EditorPreferences>(readPreferences());

let monaco: MonacoApi | undefined;
let editor: Monaco.editor.IStandaloneCodeEditor | undefined;
let model: Monaco.editor.ITextModel | undefined;
let disposed = false;
let applyingExternalValue = false;
let feedbackTimer: number | undefined;
const disposables: Monaco.IDisposable[] = [];
const instanceId = `${Date.now()}-${Math.random().toString(36).slice(2)}`;

const resolvedFileName = computed(() => props.fileName || codeFileName(props.language));
const shellThemeClass = computed(() => `editor-theme-${preferences.value.theme}`);
const stageStyle = computed(() => ({ '--editor-height': `${Math.max(320, props.height)}px` }));
const completionHint = computed(() => `${navigatorPlatformShortcut()} + Space 补全`);
const submitHint = computed(() => `${navigatorPlatformShortcut()} + Enter ${props.submitShortcutLabel}`);

function readPreferences(): EditorPreferences {
  const fallback: EditorPreferences = { theme: 'dark', fontSize: 14, minimap: true, wordWrap: false };
  try {
    const stored = window.localStorage.getItem(PREFERENCE_KEY);
    if (!stored) return fallback;
    const parsed = JSON.parse(stored) as Partial<EditorPreferences>;
    return {
      theme: parsed.theme === 'light' ? 'light' : 'dark',
      fontSize: typeof parsed.fontSize === 'number' ? Math.min(22, Math.max(12, parsed.fontSize)) : 14,
      minimap: parsed.minimap !== false,
      wordWrap: parsed.wordWrap === true
    };
  } catch {
    return fallback;
  }
}

function savePreferences() {
  try {
    window.localStorage.setItem(PREFERENCE_KEY, JSON.stringify(preferences.value));
  } catch {
    // Editor preferences are optional when browser storage is unavailable.
  }
}

function navigatorPlatformShortcut() {
  return typeof navigator !== 'undefined' && /Mac|iPhone|iPad/.test(navigator.platform) ? '⌘' : 'Ctrl';
}

function editorOptions(): Monaco.editor.IStandaloneEditorConstructionOptions {
  return {
    model,
    ariaLabel: props.ariaLabel,
    theme: preferences.value.theme === 'dark' ? 'codingstar-dark' : 'codingstar-light',
    readOnly: props.disabled,
    domReadOnly: props.disabled,
    automaticLayout: true,
    fontFamily: '"JetBrains Mono", "Cascadia Code", "SFMono-Regular", Consolas, "Liberation Mono", monospace',
    fontLigatures: true,
    fontSize: preferences.value.fontSize,
    lineHeight: Math.round(preferences.value.fontSize * 1.65),
    letterSpacing: 0.1,
    lineNumbers: 'on',
    lineNumbersMinChars: 3,
    glyphMargin: false,
    folding: true,
    foldingHighlight: true,
    showFoldingControls: 'mouseover',
    stickyScroll: { enabled: true, maxLineCount: 4 },
    minimap: {
      enabled: preferences.value.minimap,
      renderCharacters: false,
      maxColumn: 90,
      showSlider: 'mouseover',
      scale: 1
    },
    scrollbar: {
      verticalScrollbarSize: 10,
      horizontalScrollbarSize: 10,
      alwaysConsumeMouseWheel: false
    },
    padding: { top: 16, bottom: 18 },
    scrollBeyondLastLine: false,
    smoothScrolling: true,
    cursorBlinking: 'smooth',
    cursorSmoothCaretAnimation: 'off',
    cursorStyle: 'line',
    cursorWidth: 2,
    renderLineHighlight: 'all',
    renderWhitespace: 'selection',
    renderControlCharacters: true,
    bracketPairColorization: { enabled: true, independentColorPoolPerBracketType: true },
    guides: {
      indentation: true,
      bracketPairs: true,
      bracketPairsHorizontal: true,
      highlightActiveIndentation: true,
      highlightActiveBracketPair: true
    },
    matchBrackets: 'always',
    autoClosingBrackets: 'always',
    autoClosingQuotes: 'always',
    autoSurround: 'languageDefined',
    autoIndent: 'full',
    formatOnPaste: true,
    formatOnType: true,
    wordWrap: preferences.value.wordWrap ? 'on' : 'off',
    wrappingIndent: 'indent',
    quickSuggestions: { other: true, comments: false, strings: false },
    quickSuggestionsDelay: 30,
    suggestOnTriggerCharacters: true,
    acceptSuggestionOnEnter: 'smart',
    tabCompletion: 'on',
    snippetSuggestions: 'top',
    wordBasedSuggestions: 'currentDocument',
    inlineSuggest: { enabled: true, showToolbar: 'onHover' },
    suggest: {
      preview: true,
      previewMode: 'subwordSmart',
      showWords: true,
      showSnippets: true,
      showMethods: true,
      showFunctions: true,
      showClasses: true,
      localityBonus: true,
      shareSuggestSelections: true
    },
    parameterHints: { enabled: true, cycle: true },
    hover: { enabled: 'on', delay: 250, sticky: true },
    links: true,
    contextmenu: true,
    mouseWheelZoom: true,
    multiCursorModifier: 'alt',
    selectionHighlight: true,
    occurrencesHighlight: 'singleFile',
    unicodeHighlight: { ambiguousCharacters: false, invisibleCharacters: true },
    largeFileOptimizations: true,
    dragAndDrop: true
  };
}

function updateStats() {
  if (!model) return;
  lineCount.value = model.getLineCount();
  characterCount.value = model.getValueLength();
}

function updateEditorPreferences() {
  if (!editor) return;
  editor.updateOptions({
    theme: preferences.value.theme === 'dark' ? 'codingstar-dark' : 'codingstar-light',
    fontSize: preferences.value.fontSize,
    lineHeight: Math.round(preferences.value.fontSize * 1.65),
    minimap: {
      enabled: preferences.value.minimap,
      renderCharacters: false,
      maxColumn: 90,
      showSlider: 'mouseover',
      scale: 1
    },
    wordWrap: preferences.value.wordWrap ? 'on' : 'off'
  });
  monaco?.editor.setTheme(preferences.value.theme === 'dark' ? 'codingstar-dark' : 'codingstar-light');
  savePreferences();
}

function setFontSize(delta: number) {
  preferences.value = {
    ...preferences.value,
    fontSize: Math.min(22, Math.max(12, preferences.value.fontSize + delta))
  };
  updateEditorPreferences();
  editor?.focus();
}

function toggleTheme() {
  preferences.value = {
    ...preferences.value,
    theme: preferences.value.theme === 'dark' ? 'light' : 'dark'
  };
  updateEditorPreferences();
}

function toggleMinimap() {
  preferences.value = { ...preferences.value, minimap: !preferences.value.minimap };
  updateEditorPreferences();
}

function toggleWordWrap() {
  preferences.value = { ...preferences.value, wordWrap: !preferences.value.wordWrap };
  updateEditorPreferences();
}

async function tidyCode() {
  if (!editor || props.disabled) return;
  await editor.getAction('editor.action.reindentlines')?.run();
  await editor.getAction('editor.action.trimTrailingWhitespace')?.run();
  editor.focus();
  showFeedback('已整理缩进');
}

async function copyCode() {
  try {
    await navigator.clipboard.writeText(model?.getValue() ?? props.modelValue);
    showFeedback('代码已复制');
  } catch {
    showFeedback('复制失败，请使用快捷键');
  }
}

function downloadCode() {
  const value = model?.getValue() ?? props.modelValue;
  const blob = new Blob([value], { type: 'text/plain;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = url;
  link.download = resolvedFileName.value;
  link.click();
  URL.revokeObjectURL(url);
  showFeedback(`已下载 ${resolvedFileName.value}`);
}

function requestReset() {
  if (props.disabled) return;
  emit('reset');
  nextTick(() => editor?.focus());
}

function showFeedback(message: string) {
  feedback.value = message;
  if (feedbackTimer !== undefined) window.clearTimeout(feedbackTimer);
  feedbackTimer = window.setTimeout(() => {
    feedback.value = '';
    feedbackTimer = undefined;
  }, 1800);
}

function toggleFullscreen() {
  isFullscreen.value = !isFullscreen.value;
  document.body.classList.toggle('code-editor-fullscreen', isFullscreen.value);
  nextTick(() => {
    editor?.layout();
    editor?.focus();
  });
}

function handleWindowKeydown(event: KeyboardEvent) {
  if (event.key === 'Escape' && isFullscreen.value) {
    event.preventDefault();
    toggleFullscreen();
  }
}

onMounted(async () => {
  window.addEventListener('keydown', handleWindowKeydown);
  try {
    monaco = await loadMonaco();
    if (disposed || !editorHost.value) return;

    const createdModel = monaco.editor.createModel(
      props.modelValue,
      monacoLanguage(props.language),
      monaco.Uri.parse(`inmemory://codingstaroj/${instanceId}/${resolvedFileName.value}`)
    );
    model = createdModel;
    const createdEditor = monaco.editor.create(editorHost.value, editorOptions());
    editor = createdEditor;

    disposables.push(createdEditor.onDidChangeModelContent(() => {
      if (applyingExternalValue) return;
      const value = createdModel.getValue();
      emit('update:modelValue', value);
      emit('change', value);
      updateStats();
    }));
    disposables.push(createdEditor.onDidChangeCursorPosition((event) => {
      cursorLine.value = event.position.lineNumber;
      cursorColumn.value = event.position.column;
    }));
    createdEditor.addCommand(monaco.KeyMod.CtrlCmd | monaco.KeyCode.Enter, () => {
      if (!props.disabled) emit('submit');
    });
    updateStats();
    loading.value = false;
    await nextTick();
    createdEditor.layout();
  } catch (reason) {
    loading.value = false;
    loadError.value = reason instanceof Error ? reason.message : '代码编辑器加载失败';
  }
});

watch(() => props.modelValue, (value) => {
  if (!model || value === model.getValue()) return;
  applyingExternalValue = true;
  model.setValue(value);
  applyingExternalValue = false;
  updateStats();
});

watch(() => props.language, (language) => {
  if (!monaco || !model) return;
  monaco.editor.setModelLanguage(model, monacoLanguage(language));
});

watch(() => props.disabled, (disabled) => {
  editor?.updateOptions({ readOnly: disabled, domReadOnly: disabled });
});

onBeforeUnmount(() => {
  disposed = true;
  window.removeEventListener('keydown', handleWindowKeydown);
  document.body.classList.remove('code-editor-fullscreen');
  if (feedbackTimer !== undefined) window.clearTimeout(feedbackTimer);
  disposables.splice(0).forEach((item) => item.dispose());
  editor?.dispose();
  model?.dispose();
});

defineExpose({
  focus: () => editor?.focus(),
  revealLine: (line: number) => editor?.revealLineInCenter(line)
});
</script>

<template>
  <section :class="['code-editor-shell', shellThemeClass, { 'is-fullscreen': isFullscreen }]" :style="stageStyle">
    <header class="editor-chrome">
      <div class="editor-file-tab" :title="resolvedFileName">
        <span class="editor-file-dot" aria-hidden="true" />
        <strong>{{ resolvedFileName }}</strong>
        <span class="editor-language-badge">{{ languageLabel(language) }}</span>
      </div>

      <div class="editor-actions" role="toolbar" aria-label="代码编辑器工具">
        <button type="button" title="自动整理当前代码的缩进" :disabled="disabled || loading" @click="tidyCode">整理</button>
        <button type="button" title="复制全部代码" :disabled="loading" @click="copyCode">复制</button>
        <button type="button" title="下载源代码文件" :disabled="loading" @click="downloadCode">下载</button>
        <span class="editor-action-divider" aria-hidden="true" />
        <button type="button" class="editor-compact-action" title="缩小字号" :disabled="loading || preferences.fontSize <= 12" @click="setFontSize(-1)">A−</button>
        <span class="editor-font-size" title="当前字号">{{ preferences.fontSize }}</span>
        <button type="button" class="editor-compact-action" title="放大字号" :disabled="loading || preferences.fontSize >= 22" @click="setFontSize(1)">A+</button>
        <button type="button" :class="{ active: preferences.wordWrap }" :aria-pressed="preferences.wordWrap" title="切换自动换行" :disabled="loading" @click="toggleWordWrap">换行</button>
        <button type="button" :class="{ active: preferences.minimap }" :aria-pressed="preferences.minimap" title="切换右侧代码小地图" :disabled="loading" @click="toggleMinimap">小地图</button>
        <button type="button" title="切换编辑器明暗主题" :disabled="loading" @click="toggleTheme">{{ preferences.theme === 'dark' ? '浅色' : '深色' }}</button>
        <button type="button" :class="{ active: isFullscreen }" :aria-pressed="isFullscreen" title="切换全屏编辑，Esc 退出" :disabled="loading" @click="toggleFullscreen">{{ isFullscreen ? '退出全屏' : '全屏' }}</button>
      </div>
    </header>

    <div class="editor-stage">
      <div v-if="loading" class="editor-loading" role="status">
        <span class="editor-loading-spinner" aria-hidden="true" />
        <strong>正在启动智能代码编辑器</strong>
        <small>加载语法高亮与代码补全...</small>
      </div>
      <div v-else-if="loadError" class="editor-load-error" role="alert">
        <strong>代码编辑器加载失败</strong>
        <span>{{ loadError }}</span>
      </div>
      <div ref="editorHost" class="monaco-editor-host" />
    </div>

    <footer class="editor-statusbar">
      <div class="editor-status-left">
        <span>Ln {{ cursorLine }}, Col {{ cursorColumn }}</span>
        <span>{{ lineCount }} 行</span>
        <span>{{ characterCount.toLocaleString('zh-CN') }} 字符</span>
        <span>空格: 4</span>
        <span>UTF-8</span>
      </div>
      <div class="editor-status-right">
        <span v-if="feedback" class="editor-feedback" aria-live="polite">{{ feedback }}</span>
        <span v-else-if="statusText" class="editor-save-status"><i aria-hidden="true" />{{ statusText }}</span>
        <span v-if="!disabled" class="editor-shortcut">{{ completionHint }}</span>
        <span v-if="!disabled" class="editor-shortcut">{{ submitHint }}</span>
        <button v-if="!disabled" type="button" class="editor-reset" @click="requestReset">{{ resetLabel }}</button>
      </div>
    </footer>
  </section>
</template>

<style scoped>
.code-editor-shell {
  overflow: hidden;
  border: 1px solid #26344b;
  border-radius: 10px;
  background: #0b1220;
    container-type: inline-size;
}

.code-editor-shell.editor-theme-light {
  border-color: #d0d5dd;
  background: #f8fafd;
  box-shadow: 0 12px 28px rgba(16, 24, 40, .08);
}

.editor-chrome,
.editor-statusbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  color: #a9b8ce;
  background: #101a2b;
}

.editor-theme-light .editor-chrome,
.editor-theme-light .editor-statusbar {
  color: #667085;
  background: #eef2f7;
}

.editor-chrome {
  min-height: 45px;
  border-bottom: 1px solid #26344b;
  padding: 0 8px 0 14px;
}

.editor-theme-light .editor-chrome {
  border-bottom-color: #d0d5dd;
}

.editor-file-tab {
  display: inline-flex;
  align-items: center;
  min-width: 0;
  gap: 8px;
  white-space: nowrap;
}

.editor-file-dot {
  width: 8px;
  height: 8px;
  flex: 0 0 auto;
  border-radius: 50%;
  background: #5ea1ff;
  box-shadow: 0 0 0 3px rgba(94, 161, 255, .13);
}

.editor-file-tab strong {
  overflow: hidden;
  color: #edf4ff;
  font: 600 .78rem/1 ui-monospace, SFMono-Regular, Consolas, monospace;
  text-overflow: ellipsis;
}

.editor-theme-light .editor-file-tab strong {
  color: #172033;
}

.editor-language-badge {
  border: 1px solid #344763;
  border-radius: 999px;
  padding: 3px 7px;
  color: #9eb3cf;
  background: rgba(255, 255, 255, .025);
  font-size: .63rem;
  line-height: 1;
}

.editor-theme-light .editor-language-badge {
  border-color: #cbd5e1;
  color: #475467;
  background: #fff;
}

.editor-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 3px;
  min-width: 0;
}

.editor-actions button,
.editor-reset {
  min-height: 30px;
  border: 1px solid transparent;
  border-radius: 5px;
  padding: 0 8px;
  color: #a9b8ce;
  background: transparent;
  font-size: .69rem;
  white-space: nowrap;
}

.editor-actions button:hover:not(:disabled),
.editor-actions button.active,
.editor-reset:hover {
  border-color: #344763;
  color: #f2f7ff;
  background: #19263a;
}

.editor-theme-light .editor-actions button,
.editor-theme-light .editor-reset {
  color: #667085;
}

.editor-theme-light .editor-actions button:hover:not(:disabled),
.editor-theme-light .editor-actions button.active,
.editor-theme-light .editor-reset:hover {
  border-color: #cbd5e1;
  color: #1d4ed8;
  background: #fff;
}

.editor-actions button:focus-visible,
.editor-reset:focus-visible {
  outline: 2px solid #5ea1ff;
  outline-offset: 1px;
}

.editor-actions button:disabled {
  opacity: .42;
}

.editor-compact-action {
  padding-right: 5px !important;
  padding-left: 5px !important;
  font-family: ui-monospace, SFMono-Regular, Consolas, monospace;
}

.editor-font-size {
  min-width: 20px;
  color: #7f91aa;
  font: .64rem/1 ui-monospace, SFMono-Regular, Consolas, monospace;
  text-align: center;
}

.editor-action-divider {
  width: 1px;
  height: 18px;
  margin: 0 3px;
  background: #2a3a52;
}

.editor-theme-light .editor-action-divider {
  background: #d0d5dd;
}

.editor-stage {
  position: relative;
  height: var(--editor-height);
  min-height: 320px;
  background: #0b1220;
}

.editor-theme-light .editor-stage {
  background: #f8fafd;
}

.monaco-editor-host {
  position: absolute;
  inset: 0;
}

.editor-loading,
.editor-load-error {
  position: absolute;
  z-index: 2;
  inset: 0;
  display: grid;
  place-content: center;
  justify-items: center;
  gap: 8px;
  padding: 30px;
  color: #c8d5e8;
  background: #0b1220;
  text-align: center;
}

.editor-theme-light .editor-loading,
.editor-theme-light .editor-load-error {
  color: #344054;
  background: #f8fafd;
}

.editor-loading strong,
.editor-load-error strong {
  font-size: .84rem;
}

.editor-loading small,
.editor-load-error span {
  max-width: 480px;
  color: #71829b;
  font-size: .72rem;
  line-height: 1.55;
}

.editor-load-error strong {
  color: #f97066;
}

.editor-loading-spinner {
  width: 24px;
  height: 24px;
  border: 2px solid #2a3a52;
  border-top-color: #5ea1ff;
  border-radius: 50%;
  animation: editor-spin .8s linear infinite;
}

.editor-statusbar {
  min-height: 31px;
  border-top: 1px solid #26344b;
  padding: 0 10px 0 13px;
  font-size: .63rem;
}

.editor-theme-light .editor-statusbar {
  border-top-color: #d0d5dd;
}

.editor-status-left,
.editor-status-right {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
}

.editor-status-left span,
.editor-shortcut {
  white-space: nowrap;
}

.editor-save-status,
.editor-feedback {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  color: #82d89c;
  white-space: nowrap;
}

.editor-save-status i {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
}

.editor-feedback {
  color: #8ec5ff;
}

.editor-reset {
  min-height: 24px;
  padding: 0 5px;
  font-size: .63rem;
}

.code-editor-shell.is-fullscreen {
  position: fixed;
  z-index: 1000;
  inset: 0;
  border: 0;
  border-radius: 0;
  box-shadow: none;
}

.code-editor-shell.is-fullscreen .editor-stage {
  height: calc(100vh - 76px);
}

:global(body.code-editor-fullscreen) {
  overflow: hidden;
}

@keyframes editor-spin {
  to { transform: rotate(360deg); }
}

@container (max-width: 720px) {
  .editor-chrome {
    align-items: stretch;
    flex-direction: column;
    gap: 6px;
    padding: 9px 10px 7px;
  }

  .editor-actions {
    overflow-x: auto;
    justify-content: flex-start;
    padding-bottom: 2px;
    scrollbar-width: thin;
  }

  .editor-stage {
    height: min(var(--editor-height), 58vh);
  }

  .editor-statusbar {
    align-items: flex-start;
    flex-direction: column;
    gap: 5px;
    padding: 7px 10px;
  }

  .editor-status-left,
  .editor-status-right {
    overflow-x: auto;
    width: 100%;
    scrollbar-width: none;
  }

  .editor-status-left::-webkit-scrollbar,
  .editor-status-right::-webkit-scrollbar {
    display: none;
  }

  .code-editor-shell.is-fullscreen .editor-stage {
    height: calc(100vh - 137px);
  }
}
@media (max-width: 900px) {
  .editor-chrome {
    align-items: stretch;
    flex-direction: column;
    gap: 6px;
    padding: 9px 10px 7px;
  }

  .editor-actions {
    overflow-x: auto;
    justify-content: flex-start;
    padding-bottom: 2px;
    scrollbar-width: thin;
  }

  .editor-stage {
    height: min(var(--editor-height), 58vh);
  }

  .editor-statusbar {
    align-items: flex-start;
    flex-direction: column;
    gap: 5px;
    padding: 7px 10px;
  }

  .editor-status-left,
  .editor-status-right {
    overflow-x: auto;
    width: 100%;
    scrollbar-width: none;
  }

  .editor-status-left::-webkit-scrollbar,
  .editor-status-right::-webkit-scrollbar {
    display: none;
  }

  .code-editor-shell.is-fullscreen .editor-stage {
    height: calc(100vh - 137px);
  }
}

@media (max-width: 560px) {
  .editor-language-badge,
  .editor-action-divider,
  .editor-actions button:nth-of-type(3),
  .editor-shortcut:first-of-type,
  .editor-status-left span:nth-child(3),
  .editor-status-left span:nth-child(4) {
    display: none;
  }

  .editor-stage {
    min-height: 380px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .editor-loading-spinner { animation-duration: 1.8s; }
}
</style>
