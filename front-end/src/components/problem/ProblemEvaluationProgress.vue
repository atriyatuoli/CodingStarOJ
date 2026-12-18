<script setup lang="ts">
import type { ProblemEvaluationChange } from '../../types';
defineProps<{ operation: ProblemEvaluationChange | null; unavailable: boolean; resuming: boolean }>();
defineEmits<{ resume: []; refresh: [] }>();
</script>

<template>
  <section v-if="operation || unavailable" class="notice" role="status" aria-live="polite" aria-label="评测数据变更进度">
    <strong v-if="unavailable">暂时无法确认变更进度</strong>
    <strong v-else-if="!operation?.effective">修改已受理，等待生效</strong>
    <strong v-else-if="operation.rejudgeComplete">评测版本已生效，相关重测已完成</strong>
    <strong v-else>评测版本已生效，相关提交正在重测</strong>
    <p v-if="unavailable || operation?.error">依赖服务暂时不可用，系统会自动重试。当前进度尚未确认。</p>
    <p v-else-if="!operation?.effective">当前仍使用原测试集与标程；所有相关重测受理后才切换。</p>
    <p v-else-if="operation.progressAvailable">共 {{ operation.total }} 次评测：已完成 {{ operation.completed }}，已被后续轮次替代 {{ operation.superseded }}，待完成 {{ operation.pending }}。</p>
    <p v-else>版本已切换，正在确认重测交接和进度。</p>
    <button v-if="operation && !operation.rejudgeComplete" type="button" class="text-button" :disabled="resuming" @click="$emit('resume')">{{ resuming ? '同步中...' : '恢复同步' }}</button>
    <button v-else-if="unavailable" type="button" class="text-button" @click="$emit('refresh')">刷新进度</button>
  </section>
</template>
