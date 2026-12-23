<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue';
import { errorMessage, listMyAssignments } from '../../api/client';
import type { StudentAssignment } from '../../types';

const rows = ref<StudentAssignment[]>([]);
const now = ref(Date.now());
const loading = ref(true);
const error = ref('');
const deadline = (row: StudentAssignment) => Date.parse(row.endsAt);
const active = computed(() => rows.value.filter(row => deadline(row) > now.value).sort((a, b) => deadline(a) - deadline(b)));
const ended = computed(() => rows.value.filter(row => deadline(row) <= now.value).sort((a, b) => deadline(b) - deadline(a)));
const date = (iso: string) => new Date(iso).toLocaleString('zh-CN', { dateStyle: 'medium', timeStyle: 'short' });
let timer: ReturnType<typeof setInterval>;

async function load() {
  loading.value = true;
  error.value = '';
  try {
    rows.value = await listMyAssignments();
    now.value = Date.now();
  } catch (cause) {
    rows.value = [];
    error.value = errorMessage(cause, '无法读取作业，请刷新重试。');
  } finally {
    loading.value = false;
  }
}

onMounted(() => {
  void load();
  timer = setInterval(() => { now.value = Date.now(); }, 10000);
});
onUnmounted(() => clearInterval(timer));
</script>

<template>
  <div class="page-stack">
    <header class="home-intro">
      <div>
        <h1>我的作业</h1>
        <p class="page-subtitle">请独立完成作业。进行中的作业题无法使用解题教练，截止后仍需遵守其他作业和竞赛限制。</p>
      </div>
      <button class="button button-secondary" :disabled="loading" @click="load">{{ loading ? '刷新中…' : '刷新' }}</button>
    </header>
    <div v-if="error" class="alert alert-error" role="alert">{{ error }}</div>
    <div v-else-if="loading" class="loading-state" role="status">正在读取作业…</div>
    <div v-else-if="!rows.length" class="content-panel empty-state">
      <strong>暂无作业</strong>
      <span>老师布置的作业会在开始后显示。</span>
    </div>
    <section v-for="row in [...active, ...ended]" v-else :key="row.id" class="content-panel">
      <header class="panel-toolbar">
        <div>
          <h2>{{ row.title }}</h2>
          <p>{{ date(row.startsAt) }} 至 {{ date(row.endsAt) }}</p>
        </div>
        <strong :class="deadline(row) > now ? 'state-active' : 'state-draft'">{{ deadline(row) > now ? '进行中' : '已截止' }}</strong>
      </header>
      <p v-if="!row.problems.length" class="empty-state">暂无可查看的题目，请稍后刷新或联系老师。</p>
      <RouterLink v-for="p in row.problems" :key="p.problemKey" :to="'/problems/' + encodeURIComponent(p.problemKey)">
        <span class="mono">{{ p.problemKey }}</span>
        <span>{{ p.title }}</span>
        <span class="entry">{{ deadline(row) > now ? '去做题' : '复盘' }} →</span>
      </RouterLink>
    </section>
  </div>
</template>

<style scoped>
.panel-toolbar { flex-wrap:wrap; }
h2 { overflow-wrap:anywhere; }
section a { display:grid; grid-template-columns:auto 1fr auto; align-items:center; gap:16px; padding:16px 22px; overflow-wrap:anywhere; }
section a + a { border-top:1px solid var(--border); }
section a:hover, section a:focus-visible { background:var(--accent-soft); }
.entry, .mono { color:var(--accent-hover); font-size:.9rem; }
.entry { white-space:nowrap; }
@media (max-width:600px) {
  section a { grid-template-columns:minmax(0,1fr) auto; gap:6px; padding:14px; }
  .entry { grid-column:2; grid-row:1 / 3; }
}
</style>
