<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { ApiError, listMyProblemGenerations } from '../../api/client';
import type { GenerationSummary } from '../../types';
import { generationStatus, stopStates } from '../../utils/problemGenerationProgress';

const props = defineProps<{ paused: boolean; disabled: boolean }>();
const emit = defineEmits<{ select: [id: string]; revoked: [] }>();
const items = ref<GenerationSummary[]>([]);
const page = ref(1);
const hasMore = ref(false);
const pending = ref(false);
const error = ref('');
let timer: number | undefined;
let version = 0;

function cancel() {
  version++;
  window.clearTimeout(timer);
  pending.value = false;
}

async function load(target = page.value, silent = false) {
  cancel();
  const current = version;
  pending.value = !silent;
  error.value = '';
  try {
    const result = await listMyProblemGenerations(target);
    if (current !== version) return;
    if (!Array.isArray(result.items)) throw new Error();
    items.value = result.items;
    hasMore.value = result.hasMore;
    page.value = target;
    if (items.value.some(item => !stopStates.has(item.status))) {
      timer = window.setTimeout(() => void load(page.value, true), 8000);
    }
  } catch (reason) {
    if (current !== version) return;
    if (reason instanceof ApiError && [401, 403].includes(reason.code)) {
      items.value = [];
      hasMore.value = false;
      emit('revoked');
    } else error.value = '任务列表暂时无法加载，请刷新重试。';
  } finally {
    if (current === version) pending.value = false;
  }
}

watch(() => props.paused, paused => paused ? cancel() : void load());
onMounted(() => { if (!props.paused) void load(); });
onBeforeUnmount(cancel);
</script>

<template>
  <section class="content-panel task-list" aria-labelledby="task-title" :aria-busy="pending">
    <div class="panel-toolbar">
      <div><h2 id="task-title">我的出题任务</h2><p>选择任务查看阶段进度和审核结果。</p></div>
      <button class="refresh" :disabled="pending" @click="load()">
        <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M20 11a8 8 0 1 0-2 6M20 4v7h-7"/></svg>刷新
      </button>
    </div>
    <div v-if="error" class="alert alert-warning" role="alert">{{ error }}</div>
    <div v-if="!items.length && !error" class="empty-state" role="status">
      <strong>{{ pending ? '正在加载任务…' : '暂无出题任务' }}</strong>
      <span v-if="!pending">提交出题要求后，任务会出现在这里。</span>
    </div>
    <ol v-else class="tasks">
      <li v-for="item in items" :key="item.generationId">
        <button class="task-row" aria-haspopup="dialog" :disabled="disabled" @click="emit('select', item.generationId)">
          <span class="task-info">
            <strong :title="item.topicHint">{{ item.topicHint || '未命名任务' }}</strong>
            <small><template v-if="item.createdAt">{{ item.createdAt.replace('T', ' ').slice(0, 16) }} <span>·</span> </template>#{{ item.generationId.slice(-8) }}</small>
          </span>
          <span class="state" :class="item.status">{{ generationStatus[item.status] || item.status }}</span>
          <svg viewBox="0 0 24 24" aria-hidden="true"><path d="m9 5 7 7-7 7"/></svg>
        </button>
      </li>
    </ol>
    <nav v-if="page > 1 || hasMore" aria-label="任务翻页">
      <button :disabled="page === 1 || pending" @click="load(page - 1)">上一页</button>
      <span>第 {{ page }} 页</span>
      <button :disabled="!hasMore || pending" @click="load(page + 1)">下一页</button>
    </nav>
  </section>
</template>

<style scoped>
.task-list { min-width: 0; }
.tasks { margin: 0; padding: 0; list-style: none; }
.tasks li + li { border-top: 1px solid var(--line); }
.task-row { display: grid; grid-template-columns: minmax(0, 1fr) auto 16px; align-items: center; gap: 12px; width: 100%; background: transparent; color: var(--text); padding: 15px 22px; text-align: left; }
.task-row:focus-visible { outline-offset: -3px; }
.task-row:is(:hover,:focus-visible) { background: var(--primary-soft); color: var(--primary-dark); }
.task-info { min-width: 0; }
.task-info strong { font-size: 14px; display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 2; overflow: hidden; overflow-wrap: anywhere; line-height: 1.5; }
.task-info small { display: block; margin-top: 5px; color: var(--muted); font-size: 12px; font-variant-numeric: tabular-nums; }
.task-info small span { margin: 0 3px; }
.state { display: flex; align-items: center; gap: 6px; color: var(--primary-dark); font-size: 12px; font-weight: 600; }
.state::before { content: ''; width: 6px; height: 6px; border-radius: 50%; background: currentColor; }
.PUBLISHED { color: #087653; }
.FAILED { color: var(--danger); }
.UNCERTAIN, .REVIEW_REQUIRED { color: #a55207; }
.EXPIRED, .QUEUED, .task-row svg { color: var(--muted); }
svg { width: 16px; height: 16px; fill: none; stroke: currentColor; stroke-width: 1.8; stroke-linecap: round; stroke-linejoin: round; }
.refresh, nav button { display: inline-flex; align-items: center; gap: 6px; color: var(--primary-dark); padding: 6px; font-size: 13px; background: transparent; white-space: nowrap; }
nav { border-top: 1px solid var(--line); padding-top: 12px; display: flex; align-items: center; justify-content: space-between; font-size: 12px; color: var(--muted); }
@media (max-width: 480px) { .task-row { gap: 6px; padding: 14px; } .task-info small { font-size: 11px; } }
</style>
