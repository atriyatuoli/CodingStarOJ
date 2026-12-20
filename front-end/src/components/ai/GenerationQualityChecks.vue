<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import type { AiProblemGeneration } from '../../types';
import { qualityFlow } from '../../utils/problemGenerationProgress';

const props = defineProps<{ task: AiProblemGeneration; tick: number }>();
const flow = computed(() => qualityFlow(props.task));
const active = computed(() => flow.value?.active);
const received = ref(0);
watch(() => active.value?.event?.sequence, () => { received.value = performance.now(); }, { immediate: true });
const elapsed = computed(() => {
  const fact = active.value?.event;
  if (!fact) return '';
  const seconds = Math.floor((fact.durationMs + Math.max(0, props.tick - received.value)) / 1000);
  return seconds < 60 ? `${seconds} 秒` : `${Math.floor(seconds / 60)} 分 ${seconds % 60} 秒`;
});
const labels: Record<string, string> = {
  done: '已通过', active: '执行中', failed: '未通过', changes: '要求修改', unknown: '无完成记录', waiting: '待执行',
};
</script>

<template>
  <section v-if="flow" class="quality" :aria-label="flow.draft ? '公开样例验证流程' : '质量检查流程'">
    <header>
      <h3>{{ flow.draft ? '公开样例验证' : '质量检查' }} <small v-if="flow.round && !flow.draft">第 {{ flow.round }} 轮</small></h3>
      <span v-if="flow.round">{{ flow.passed }} / {{ flow.rows.length }} 项通过</span>
    </header>
    <ol>
      <li v-for="(row, index) in flow.rows" :key="row.id" :class="row.state"
          :aria-current="row.state === 'active' ? 'step' : undefined">
        <span class="mark" aria-hidden="true">
          <svg v-if="row.state === 'done'" viewBox="0 0 16 16"><path d="m3 8 3.5 3.5L13 5"/></svg>
          <template v-else-if="row.state === 'failed' || row.state === 'changes'">!</template>
          <template v-else>{{ index + 1 }}</template>
        </span>
        <strong>{{ row.label }}</strong>
        <span v-if="row.event?.quality && row.event.quality.total > 1" class="amount">
          {{ row.event.quality.completed }} / {{ row.event.quality.total }} {{ row.unit }}
        </span>
        <span class="status">{{ labels[row.state] }}</span>
        <div v-if="row.failure" class="failure-detail">{{ row.failure }}</div>
        <div v-if="row.state === 'active'" class="current">
          <progress v-if="row.event?.quality && row.event.quality.total > 1" :aria-label="row.label"
            :value="row.event.quality.completed" :max="row.event.quality.total" />
          <div>{{ row.detail }}<time v-if="elapsed">{{ elapsed }}</time></div>
        </div>
      </li>
    </ol>
  </section>
</template>

<style scoped>
.quality { border: 1px solid var(--line); border-radius: 12px; font-size: 13px; font-variant-numeric: tabular-nums; overflow: hidden; margin-bottom: 22px; }
header, .current div { display: flex; justify-content: space-between; align-items: baseline; gap: 8px; }
header { padding: 13px 16px; border-bottom: 1px solid var(--line); background: var(--surface-soft); }
h3 { font-size: 14px; margin: 0; }
small, header span, .amount, .status, .current { font-size: 12px; font-weight: 400; color: var(--muted); }
small { margin-left: 6px; }
ol { margin: 0; padding: 6px; list-style: none; }
li { display: grid; align-items: center; grid-template-columns: 20px minmax(0, 1fr) auto auto; gap: 6px 10px; padding: 10px; border-radius: 7px; }
strong { font-weight: 550; }
.mark { display: grid; place-items: center; width: 20px; height: 20px; border-radius: 50%; background: var(--surface-muted); color: var(--muted); font-size: 11px; font-weight: 600; }
.mark svg { width: 14px; fill: none; stroke: currentColor; stroke-width: 2; stroke-linecap: round; stroke-linejoin: round; }
.status { grid-column: 4; }
.done .mark { background: var(--success-soft); color: #087653; }
.done .status { color: #087653; }
.failed .mark, .changes .mark { background: var(--danger-soft); color: var(--danger); }
.failed .status, .changes .status { color: var(--danger); }
.waiting, .unknown { color: var(--muted); }
.active { background: var(--primary-soft); }
.active .mark { color: white; background: var(--primary); }
.active strong, .active .amount, .active .status { color: var(--primary-dark); font-weight: 600; }
.current { grid-column: 2 / -1; line-height: 1.6; }
.failure-detail { grid-column: 1 / -1; background: var(--danger-soft); padding: 10px; border-radius: 6px; line-height: 1.65; }
time { flex-shrink: 0; }
progress { display: block; width: 100%; height: 5px; margin: 4px 0 8px; border: 0; appearance: none; border-radius: 6px; overflow: hidden; background: #dce6f6; }
progress::-webkit-progress-bar { background: transparent; }
progress::-webkit-progress-value { background: var(--primary); }
progress::-moz-progress-bar { background: var(--primary); }
@media (max-width: 420px) {
  li { padding: 9px 6px; column-gap: 6px; }
  .current { grid-column: 1 / -1; }
}
</style>
