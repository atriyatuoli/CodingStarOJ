<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue';
import { ApiError, createSelfRunSender, getSelfRun } from '../../api/client';
import type { Language, ProblemSample, SelfRunInput, SelfRunResult, SelfRunStatus } from '../../types';

const props = defineProps<{
  problemKey: string;
  language: Language;
  sourceCode: string;
  samples: ProblemSample[];
  disabled?: boolean;
  practiceSample?: { inputData: string; outputData: string };
}>();
const emit = defineEmits<{ compared: [value: { stdin: string; stdout: string }] }>();
const expanded = ref(false);
const tab = ref<'input' | 'result'>('input');
const openTab = (next: 'input' | 'result') => {
  expanded.value = !expanded.value || tab.value !== next;
  tab.value = next;
};
const stdin = ref(props.samples[0]?.inputData ?? '');
const expected = ref<string | undefined>(props.samples[0]?.outputData);
const selectedSample = ref(props.samples.length ? '0' : '');
const loadSample = (position: string) => {
  const sample = position === '' ? undefined : props.samples[Number(position)];
  selectedSample.value = position;
  stdin.value = sample?.inputData ?? '';
  expected.value = sample?.outputData;
};
const editInput = (event: Event) => {
  selectedSample.value = '';
  expected.value = undefined;
  stdin.value = (event.target as HTMLTextAreaElement).value;
};
watch(() => props.problemKey, () => {
  expanded.value = false;
  tab.value = 'input';
  loadSample(props.samples.length ? '0' : '');
});
watch(() => props.practiceSample, sample => {
  if (!sample || props.disabled) return;
  selectedSample.value = '';
  stdin.value = sample.inputData;
  expected.value = sample.outputData;
  expanded.value = true;
  tab.value = 'input';
});
const pending = ref(false);
const error = ref('');
const result = ref<SelfRunResult | null>(null);
let send = createSelfRunSender();
let pollingTimer: ReturnType<typeof setTimeout> | undefined;
let active: AbortController | undefined;
const acceptedId = ref('');
const snapshot = ref<(SelfRunInput & { expected?: string }) | null>(null);
const edited = computed(() => snapshot.value && (snapshot.value.language !== props.language
  || snapshot.value.sourceCode !== props.sourceCode || snapshot.value.stdin !== stdin.value));
const statusLabels: Record<SelfRunStatus, string> = {
  QUEUED: '排队中', RUNNING: '运行中', SUCCEEDED: '运行完成', COMPILE_ERROR: '编译错误',
  RUNTIME_ERROR: '运行错误', TIME_LIMIT: '超出时间限制', MEMORY_LIMIT: '超出内存限制',
  OUTPUT_LIMIT: '超出输出限制', BUSY: '自测资源繁忙，请稍后重试', SYSTEM_ERROR: '自测服务异常'
};
// Match OutputComparator for line endings, trailing spaces and final blank lines.
const normalizeOutput = (text: string) => text.replace(/\r\n?/g, '\n')
  .split('\n').map(line => line.trimEnd()).join('\n').trimEnd();
const verdict = computed(() => {
  if (error.value) return null;
  const run = result.value;
  if (!run) return pending.value ? { tone: 'info', icon: '…', label: '正在创建自测…' } : null;
  const label = statusLabels[run.status];
  if (run.status === 'RUNNING' || run.status === 'QUEUED') return { tone: 'info', icon: '…', label };
  if (run.status !== 'SUCCEEDED') return { tone: 'fail', icon: '!', label };
  const target = snapshot.value?.expected;
  if (target == null) return { tone: 'info', icon: '✓', label: '运行成功 · 自定义输入，未判定正误' };
  if (run.stdout == null || run.stdout.endsWith('\n[输出已截断]')) {
    return { tone: 'info', icon: 'i', label: '输出不完整，无法比对样例' };
  }
  return normalizeOutput(run.stdout) === normalizeOutput(target)
    ? { tone: 'pass', icon: '✓', label: '当前样例通过' }
    : { tone: 'fail', icon: '×', label: '样例未通过 · 输出与期望不符' };
});
const resetRun = () => {
  active?.abort();
  clearTimeout(pollingTimer);
  send = createSelfRunSender();
  pending.value = false;
  acceptedId.value = '';
  error.value = '';
  result.value = null;
  snapshot.value = null;
};
watch([() => props.problemKey, () => props.disabled], resetRun);
onBeforeUnmount(resetRun);

const poll = async (problemKey: string, runId: string, signal: AbortSignal) => {
  try {
    const progress = await getSelfRun(problemKey, runId, signal);
    if (signal.aborted) return;
    if (progress?.runId !== runId || !Object.prototype.hasOwnProperty.call(statusLabels, progress.status)) {
      throw new Error('自测结果暂时无法读取，请重试。');
    }
    result.value = progress;
    if (progress.status === 'QUEUED' || progress.status === 'RUNNING') {
      pollingTimer = setTimeout(() => void poll(problemKey, runId, signal), 1000);
      return;
    }
    if (snapshot.value && progress.status === 'SUCCEEDED' && typeof progress.stdout === 'string'
        && !progress.stdout.endsWith('\n[输出已截断]') && snapshot.value.stdin === props.practiceSample?.inputData) {
      emit('compared', { stdin: snapshot.value.stdin, stdout: progress.stdout });
    }
    acceptedId.value = '';
    pending.value = false;
  } catch (reason) {
    if (signal.aborted) return;
    if (reason instanceof ApiError && [401, 403, 404].includes(reason.code)) {
      acceptedId.value = '';
      result.value = null;
    }
    error.value = reason instanceof Error ? reason.message : '获取自测结果失败，请重试。';
    pending.value = false;
  }
};

const run = async () => {
  if (props.disabled || pending.value || (!acceptedId.value && !props.sourceCode.trim())) return;
  expanded.value = true;
  tab.value = 'result';
  pending.value = true;
  error.value = '';
  const problemKey = props.problemKey;
  active = new AbortController();
  const { signal } = active;
  try {
    if (!acceptedId.value) {
      result.value = null;
      const input = { language: props.language, sourceCode: props.sourceCode, stdin: stdin.value };
      snapshot.value = { ...input, expected: expected.value };
      const { runId } = await send(problemKey, input);
      if (signal.aborted) return;
      acceptedId.value = runId;
    }
    await poll(problemKey, acceptedId.value, signal);
  } catch (reason) {
    if (signal.aborted) return;
    error.value = reason instanceof Error ? reason.message : '自测失败，请重试。';
    pending.value = false;
  }
};
</script>

<template>
  <div class="code-submit-bar code-submit-bar-enhanced" :class="{ 'self-run-toolbar': !disabled }">
    <div v-if="!disabled" class="self-run-tabs" role="tablist" aria-label="自测面板">
      <button class="text-button" type="button" role="tab" :aria-selected="expanded && tab === 'input'" @click="openTab('input')">自测输入</button>
      <button class="text-button" type="button" role="tab" :aria-selected="expanded && tab === 'result'" @click="openTab('result')">运行结果</button>
    </div>
    <slot v-else name="shortcut" />
    <div class="self-run-actions">
      <button v-if="!disabled" class="button button-secondary" type="button"
        :disabled="pending || (!acceptedId && !sourceCode.trim())" @click="run">{{ error && acceptedId ? '重试查询' : '运行自测' }}</button>
      <slot name="submit" />
    </div>
  </div>
  <section v-if="!disabled && expanded" class="self-run-panel" aria-label="代码自测">
    <div class="self-run-body">
      <div v-if="tab === 'input'" class="self-run-content" role="tabpanel" aria-label="自测输入">
        <div class="self-run-input-heading">
          <label for="self-run-input">标准输入</label>
          <select v-if="samples.length" :value="selectedSample" aria-label="载入公开样例"
            @change="loadSample(($event.target as HTMLSelectElement).value)">
            <option value="" disabled>自定义输入</option>
            <option v-for="(sample, position) in samples" :key="position" :value="String(position)">样例 {{ sample.index }}</option>
          </select>
        </div>
        <textarea id="self-run-input" :value="stdin" rows="4" spellcheck="false" @input="editInput" />
        <div v-if="expected !== undefined"><strong>样例期望输出</strong><pre>{{ expected || '（无输出）' }}</pre></div>
      </div>
      <div v-else class="self-run-content" role="tabpanel" aria-label="运行结果">
        <div v-if="verdict" class="run-verdict" :class="verdict.tone" role="status">
          <span aria-hidden="true">{{ verdict.icon }}</span>
          <strong>{{ verdict.label }}</strong>
        </div>
        <span v-if="edited" class="muted">上次运行后已修改，以下是运行时的结果。</span>
        <span v-if="!snapshot" class="muted">尚未运行自测。</span>
        <p v-if="error" class="alert alert-error" role="alert">{{ error }}</p>
        <template v-if="result && result.status !== 'QUEUED' && result.status !== 'RUNNING'">
          <div v-if="result.stderr"><strong>标准错误</strong><pre>{{ result.stderr }}</pre></div>
          <div v-if="result.diagnostics"><strong>诊断信息</strong><pre>{{ result.diagnostics }}</pre></div>
          <div><strong>标准输出</strong><pre>{{ result.stdout || '（无输出）' }}</pre></div>
          <div v-if="snapshot?.expected !== undefined"><strong>样例期望输出</strong><pre>{{ snapshot.expected || '（无输出）' }}</pre></div>
          <div v-if="result.timeMs != null || result.memoryKb != null" class="self-run-resources">
            <span v-if="result.timeMs != null">用时 {{ result.timeMs }} ms</span>
            <span v-if="result.memoryKb != null">内存 {{ result.memoryKb }} KB</span>
          </div>
        </template>
      </div>
    </div>
  </section>
</template>

<style scoped>
.self-run-panel { min-width: 0; border: 1px solid var(--line); border-radius: var(--radius-md); }
.self-run-toolbar, .self-run-input-heading, .self-run-resources { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.self-run-toolbar { flex-direction: row; justify-content: space-between; }
.self-run-tabs, .self-run-actions { display: flex; align-items: center; gap: 8px; }
.self-run-actions { flex-shrink: 0; }
.self-run-tabs [aria-selected="true"] { color: var(--text-strong); border-bottom: 2px solid var(--brand); }
.self-run-resources { color: var(--muted); font-size: .76rem; }
.self-run-body { display: grid; gap: 10px; padding: 12px; border-top: 1px solid var(--line); font-size: .82rem; }
.self-run-content { display: grid; grid-template-columns: minmax(0, 1fr); gap: 10px; max-height: min(32vh, 18rem); overflow: auto; }
.run-verdict {
  display: flex; align-items: center; gap: 10px; padding: 10px 12px;
  border-left: 4px solid currentColor; border-radius: var(--radius-md);
  font-size: 1rem; line-height: 1.4; color: #1d4ed8; background: #eff6ff;
}
.run-verdict.pass { color: #047451; background: #ecfdf5; }
.run-verdict.fail { color: #b91c1c; background: #fef2f2; }
.run-verdict span {
  display: grid; place-items: center; flex: 0 0 22px; height: 22px;
  border: 2px solid currentColor; border-radius: 50%; font-weight: 800; line-height: 1;
}
.self-run-input-heading { justify-content: space-between; }
.self-run-body textarea, .self-run-body pre {
  box-sizing: border-box; width: 100%; font: .82rem/1.5 ui-monospace, Consolas, monospace;
}
.self-run-body textarea { resize: vertical; }
.self-run-body pre {
  max-height: 14rem; overflow: auto; margin: 5px 0 0; padding: 8px;
  border-radius: var(--radius-md); background: var(--surface-soft);
}
</style>
