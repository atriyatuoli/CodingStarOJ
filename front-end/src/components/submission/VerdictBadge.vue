<script setup lang="ts">
import type { CaseStatus, Verdict } from '../../types';

defineProps<{ verdict: Verdict | CaseStatus }>();

const labels: Record<string, string> = {
  PENDING: '等待评测',
  ACCEPTED: '通过',
  WRONG_ANSWER: '答案错误',
  COMPILE_ERROR: '编译错误',
  RUNTIME_ERROR: '运行错误',
  TIME_LIMIT_EXCEEDED: '超出时间限制',
  MEMORY_LIMIT_EXCEEDED: '超出内存限制',
  SYSTEM_ERROR: '系统错误'
};

function labelFor(verdict: Verdict | CaseStatus) {
  return labels[verdict] ?? verdict;
}
</script>

<template>
  <span :class="['verdict', `verdict-${verdict.toLowerCase()}`]">{{ labelFor(verdict) }}</span>
</template>
