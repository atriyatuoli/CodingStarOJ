<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { ApiError, retryAiGeneration } from '../../api/client';
import type { AiTaskExecution } from '../../types';

const props = defineProps<{ generationId: string; status: string; execution?: AiTaskExecution | null; kind: 'INPUT' | 'PROBLEM'; resumeCandidateCount?: number; duplicateGenerator?: boolean; invalidGenerator?: boolean; reviewFailure?: boolean; retryable?: boolean; retryFromTests?: boolean }>();
const retryReview = computed(() => props.kind === 'PROBLEM' && props.status === 'FAILED' && props.reviewFailure);
const replacePlan = computed(() => props.kind === 'PROBLEM' && props.status === 'FAILED' && props.duplicateGenerator);
const failedProblem = computed(() => props.kind === 'PROBLEM' && props.status === 'FAILED'
  && (props.retryable ?? (replacePlan.value || retryReview.value)));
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
  <div v-if="status === 'UNCERTAIN' || failedProblem" class="ai-retry content-panel">
    <h3 v-if="execution?.retryGenerationId">已有重试任务</h3>
    <h3 v-else-if="retryFromTests">从初审后继续</h3>
    <h3 v-else>{{ invalidGenerator ? '重试并复核输入规格' : replacePlan ? '重新生成测试计划' : '核对后手动重试' }}</h3>
    <p v-if="execution?.retryGenerationId" class="form-hint">请进入已有任务查看最新进度和审核结果。</p>
    <p v-else-if="retryFromTests" class="form-hint">保留已确认的题面、样例、标程和题解，无需再次初审。新任务将重新生成正式测试数据，执行全部校验后交由教师终审。</p>
    <p v-else-if="invalidGenerator" class="form-hint">没有可核验的完整初审版本。新任务会重新核对题面、样例和输入规格。请再次初审，通过后重新生成测试计划。原任务会保留。</p>
    <p v-else-if="replacePlan" class="form-hint">沙箱检测到重复输入。新任务会排除原测试计划，初审通过后再生成测试数据。</p>
    <p v-else-if="retryReview" class="form-hint">重试会新建任务。请重新初审题面和标程，通过后系统才会准备正式测试数据，重新执行沙箱校验和独立审核。重试原因仅供记录，不会作为修改意见发给模型。</p>
    <p v-else-if="failedProblem" class="form-hint">重试会保留原记录，按原要求新建任务。题面和标程仍需初审，确认后才会生成正式测试数据。</p>
    <p v-else class="form-hint">原请求可能仍在执行或已计费。重试会建立独立任务，保留原记录，候选仍需重新验证和审核。</p>
    <p v-if="kind === 'PROBLEM' && !retryFromTests && !execution?.retryGenerationId" class="form-hint">
      <template v-if="resumeCandidateCount">已保存 {{ resumeCandidateCount }} 个阶段的结果。校验通过后可复用，缺失或失效的阶段会重新生成，最终审核仍可能计费。</template>
      <template v-else>没有可用的阶段记录，本次将从头生成，可能再次计费。</template>
    </p>
    <button v-if="execution?.retryGenerationId" class="button button-secondary" @click="emit('retried', execution.retryGenerationId, '')">查看已创建的重试任务</button>
    <p v-else-if="exhausted" class="form-hint">该任务链的人工重试次数已耗尽。</p>
    <template v-else>
      <label class="form-field"><span>重试原因</span><textarea v-model="reason" maxlength="200" :disabled="busy || Boolean(pending)" placeholder="请填写核对结果或重试原因" /></label>
      <label class="check-control"><input v-model="confirmed" type="checkbox" :disabled="busy || Boolean(pending)" /><span>我已核对原请求，确认重新生成可能再次计费。</span></label>
      <button class="button button-primary" :disabled="busy || !confirmed || !reason.trim()" @click="retry">{{ busy ? '正在确认受理...' : pending ? '核对同一重试请求' : retryFromTests ? '确认从测试数据开始重试' : '确认并新建重试任务' }}</button>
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
