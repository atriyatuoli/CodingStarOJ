<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { ApiError, retryAiGeneration } from '../../api/client';
import type { AiTaskExecution } from '../../types';

const props = defineProps<{ generationId: string; status: string; execution?: AiTaskExecution | null; kind: 'INPUT' | 'PROBLEM'; resumeCandidateCount?: number; duplicateGenerator?: boolean; reviewFailure?: boolean }>();
const retryReview = computed(() => props.kind === 'PROBLEM' && props.status === 'FAILED' && props.reviewFailure);
const replacePlan = computed(() => props.kind === 'PROBLEM' && props.status === 'FAILED' && props.duplicateGenerator);
const emit = defineEmits<{ retried: [id: string, key: string] }>();
const reason = ref('');
const confirmed = ref(false);
const busy = ref(false);
const error = ref('');
const pending = ref<{ key: string; reason: string } | null>(null);
const storageKey = computed(() => `codingstaroj.ai-retry.${props.generationId}`);
const exhausted = computed(() => props.execution && props.execution.manualRetries >= props.execution.maxManualRetries);
const active = computed(() => ['QUEUED', 'GENERATING', 'VALIDATING', 'EXECUTING'].includes(props.status));

watch(() => props.generationId, () => {
  reason.value = '';
  confirmed.value = false;
  error.value = '';
  pending.value = null;
  try {
    const saved = JSON.parse(sessionStorage.getItem(storageKey.value) || 'null');
    if (saved && typeof saved.key === 'string' && typeof saved.reason === 'string') {
      pending.value = saved;
      reason.value = saved.reason;
      confirmed.value = true;
    }
  } catch { /* The in-memory attempt still prevents duplicate clicks. */ }
}, { immediate: true });

async function retry() {
  if (busy.value || !confirmed.value || !reason.value.trim() || exhausted.value) return;
  const id = props.generationId;
  const key = storageKey.value;
  const attempt = pending.value || { key: `retry-${crypto.randomUUID()}`, reason: reason.value.trim() };
  pending.value = attempt;
  try { sessionStorage.setItem(key, JSON.stringify(attempt)); } catch { /* Retain the in-memory key. */ }
  busy.value = true;
  error.value = '';
  try {
    const next = await retryAiGeneration(props.kind, id, { confirmPossibleCharge: true, reason: attempt.reason }, attempt.key);
    try { sessionStorage.removeItem(key); } catch { /* The original task remains queryable. */ }
    if (props.generationId === id) emit('retried', next.generationId, attempt.key);
  } catch (failure) {
    if (props.generationId !== id) return;
    if (failure instanceof ApiError && failure.code >= 400 && failure.code < 500) {
      pending.value = null;
      try { sessionStorage.removeItem(key); } catch { /* The request was explicitly rejected. */ }
    }
    error.value = `${failure instanceof Error ? failure.message : '重试请求未确认'}。可使用同一请求再次核对，请勿据此认定原模型已取消。`;
  } finally { busy.value = false; }
}
</script>

<template>
  <div v-if="execution" class="ai-attempt-details">
    <p class="form-hint">工作流请求共 {{ execution.generationCalls + execution.repairCalls }} 次，其中修复请求 {{ execution.repairCalls }} 次。每次请求可能调用多次模型。人工重试 {{ execution.manualRetries }} / {{ execution.maxManualRetries }} 次。</p>
    <p v-if="active" class="form-hint">任务超时上限（含排队）：{{ execution.remainingMs >= 60000 ? '距截止约 ' + Math.ceil(execution.remainingMs / 60000) + ' 分钟' : '距截止不足 1 分钟' }}。完成后会立即更新。</p>
    <p v-if="execution.parentGenerationId" class="form-hint">原任务：<code>{{ execution.parentGenerationId }}</code>；原因：{{ execution.retryReason }}</p>
  </div>
  <div v-if="status === 'UNCERTAIN' || replacePlan || retryReview" class="ai-retry content-panel">
    <h3>{{ replacePlan ? '重新生成测试计划' : '核对后手动重试' }}</h3>
    <p v-if="replacePlan" class="form-hint">沙箱检测到重复输入。重试将新建任务，排除原测试计划，重新生成并审核测试数据，可能再次计费。</p>
    <p v-else-if="retryReview" class="form-hint">本轮审核未通过。新任务会复用可用阶段，重新执行沙箱校验与审核。</p>
    <p v-else class="form-hint">原请求可能仍在执行或已计费。重试会建立独立任务，保留原记录，候选仍需重新验证和审核。</p>
    <p v-if="kind === 'PROBLEM' && !execution?.retryGenerationId" class="form-hint">
      <template v-if="resumeCandidateCount">已保存 {{ resumeCandidateCount }} 个阶段的结果。校验通过后可复用，缺失或失效的阶段会重新生成，最终审核仍可能计费。</template>
      <template v-else>没有可用的阶段记录，本次将从头生成，可能再次计费。</template>
    </p>
    <button v-if="execution?.retryGenerationId" class="button button-secondary" @click="emit('retried', execution.retryGenerationId, '')">查看已创建的重试任务</button>
    <p v-else-if="exhausted" class="form-hint">该任务链的人工重试次数已耗尽。</p>
    <template v-else>
      <label class="form-field"><span>重试原因</span><textarea v-model="reason" maxlength="200" :disabled="busy || Boolean(pending)" placeholder="请填写核对结果或重试原因" /></label>
      <label class="check-control"><input v-model="confirmed" type="checkbox" :disabled="busy || Boolean(pending)" /><span>我已核对原请求，确认重新生成可能再次计费。</span></label>
      <button class="button button-primary" :disabled="busy || !confirmed || !reason.trim()" @click="retry">{{ busy ? '正在确认受理...' : pending ? '核对同一重试请求' : '确认并新建重试任务' }}</button>
      <p v-if="error" class="alert alert-error" role="alert">{{ error }}</p>
      <button v-if="error" class="button button-secondary" :disabled="busy" @click="emit('retried', generationId, '')">刷新原任务记录</button>
    </template>
  </div>
</template>

<style scoped>
.ai-retry { display: grid; gap: 12px; padding: 16px; }
.ai-retry, .ai-attempt-details { font-family: var(--font-body, sans-serif); }
.ai-retry h3 { margin: 0; font-size: 1rem; }
.ai-attempt-details { display: grid; gap: 4px; margin: 12px 0; overflow-wrap: anywhere; }
.ai-retry textarea { min-height: 72px; }
</style>
