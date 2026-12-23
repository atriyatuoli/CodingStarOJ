<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { errorMessage, listCoachAssignments, listManagedProblems, removeCoachAssignment, saveCoachAssignment } from '../../api/client';
import type { CoachAssignment, ProblemAdminSummary } from '../../types';

const rows = ref<CoachAssignment[]>([]);
const catalog = ref<ProblemAdminSummary[]>([]);
const busy = ref(false);
const loading = ref(true);
const loadFailed = ref(false);
const error = ref('');
const notice = ref('');
const keyword = ref('');
const deleting = ref<number>();
const localTime = (date: Date) => new Date(date.getTime() - date.getTimezoneOffset() * 60000)
  .toISOString().slice(0, 16);
const draft = ref<{
  id?: number; title: string; usernames: string; problemIds: number[]; startsAt: string; endsAt: string
}>();
const usernames = computed(() => [...new Set(draft.value?.usernames.split(/[\s,，]+/).filter(Boolean))]);
const available = computed(() => new Map(catalog.value.filter(p =>
  Number.isSafeInteger(p.domainId) && p.domainId > 0 && !p.archived && p.publicationStatus === 'PUBLISHED'
  && p.referenceReady && p.hiddenByContest === false
).map(p => [p.domainId, p])));
const choices = computed(() => {
  const search = keyword.value.trim().toLowerCase();
  return [...available.value.values()].filter(p => (p.id + ' ' + p.title).toLowerCase().includes(search));
});
const unavailable = computed(() => draft.value?.problemIds.filter(id => !available.value.has(id)) ?? []);

async function load() {
  loading.value = true;
  loadFailed.value = false;
  error.value = '';
  try {
    [rows.value, catalog.value] = await Promise.all([listCoachAssignments(), listManagedProblems()]);
  } catch (cause) {
    loadFailed.value = true;
    rows.value = [];
    catalog.value = [];
    error.value = errorMessage(cause, '读取作业失败，请重试。');
  } finally {
    loading.value = false;
  }
}

function edit(row?: CoachAssignment) {
  deleting.value = undefined;
  keyword.value = error.value = notice.value = '';
  draft.value = row
    ? { id: row.id, title: row.title, usernames: row.usernames.join('\n'), problemIds: [...row.problemIds],
        startsAt: localTime(new Date(row.startsAt)), endsAt: localTime(new Date(row.endsAt)) }
    : { title: '', usernames: '', problemIds: [], startsAt: localTime(new Date()), endsAt: '' };
}

function toggle(id: number) {
  if (!draft.value) return;
  const ids = draft.value.problemIds;
  const index = ids.indexOf(id);
  if (index < 0) ids.push(id);
  else ids.splice(index, 1);
}

async function save() {
  const item = draft.value;
  if (!item || busy.value) return;
  const start = new Date(item.startsAt), end = new Date(item.endsAt);
  if (!item.title.trim() || !usernames.value.length || !item.problemIds.length || !(start < end)) {
    error.value = '请填写作业名称、学生和题目，并确保截止时间晚于开始时间。';
    return;
  }
  if (unavailable.value.length) {
    error.value = '请先移除不可用的题目，再保存修改。';
    return;
  }
  if (usernames.value.length > 500 || item.problemIds.length > 500) {
    error.value = '每份作业最多可选 500 名学生和 500 道题。';
    return;
  }
  busy.value = true;
  error.value = '';
  try {
    const saved = await saveCoachAssignment({
      title: item.title.trim(), usernames: usernames.value, problemIds: item.problemIds,
      startsAt: start.toISOString(), endsAt: end.toISOString()
    }, item.id);
    rows.value = [saved, ...rows.value.filter(row => row.id !== saved.id)];
    draft.value = undefined;
    notice.value = item.id === undefined ? '作业已布置，学生可在开始后查看。' : '已保存作业。';
  } catch (cause) {
    error.value = errorMessage(cause, '保存失败，请重试。');
  } finally {
    busy.value = false;
  }
}

async function withdraw(id: number) {
  if (busy.value || deleting.value !== id) return;
  busy.value = true;
  error.value = notice.value = '';
  try {
    await removeCoachAssignment(id);
    rows.value = rows.value.filter(row => row.id !== id);
    deleting.value = undefined;
    notice.value = '已撤回作业。';
  } catch (cause) {
    error.value = errorMessage(cause, '撤回失败，请重试。');
  } finally {
    busy.value = false;
  }
}

onMounted(load);
</script>

<template>
  <div class="page-stack">
    <header class="admin-page-header">
      <div>
        <RouterLink to="/admin" class="back-link">← 返回管理后台</RouterLink>
        <h1>作业管理</h1>
        <p class="page-subtitle">作业开始后，指定学生需独立完成所选题目。截止前系统会自动关闭这些题目的解题教练。</p>
      </div>
      <button v-if="!draft && !loading && !loadFailed" class="button button-primary" :disabled="busy" @click="edit()">布置作业</button>
    </header>
    <p v-if="notice" role="status" class="alert alert-success">{{ notice }}</p>
    <div v-if="error" role="alert" class="alert alert-error">
      {{ error }}
      <button v-if="loadFailed" class="text-button" @click="load">重新加载</button>
    </div>
    <form v-if="draft" class="content-panel" @submit.prevent="save">
      <header class="panel-toolbar">
        <h2>{{ draft.id === undefined ? '布置作业' : '编辑作业' }}</h2>
        <span>{{ usernames.length }} 名学生 · {{ draft.problemIds.length }} 道题</span>
      </header>
      <fieldset class="editor" :disabled="busy">
        <div class="form-grid">
          <label class="form-field">
            <span>作业名称</span>
            <input v-model="draft.title" name="title" required maxlength="160" placeholder="例如，数组与枚举周练" />
          </label>
          <label class="form-field">
            <span>学生账号</span>
            <textarea v-model="draft.usernames" name="usernames" rows="4" required placeholder="每行一个账号，也可用空格或逗号分隔"></textarea>
          </label>
          <div class="dates">
            <label class="form-field"><span>开始时间</span><input v-model="draft.startsAt" name="startsAt" type="datetime-local" required /></label>
            <label class="form-field"><span>截止时间</span><input v-model="draft.endsAt" name="endsAt" type="datetime-local" required /></label>
          </div>
          <small class="muted">按浏览器所在时区填写，学生账号自动去重。</small>
        </div>
        <div class="picker">
          <label class="form-field">
            <span>选择题目</span>
            <input v-model="keyword" type="search" placeholder="按题号或标题搜索" @keydown.enter.prevent />
          </label>
          <div v-for="id in unavailable" :key="id" class="alert alert-error actions">
            <span>题目不可用 · {{ catalog.find(p => p.domainId === id)?.title ?? '原题已不在题库中' }}</span>
            <button type="button" class="text-button" @click="toggle(id)">移除</button>
          </div>
          <div class="choices">
            <label v-for="p in choices" :key="p.domainId">
              <input type="checkbox" :checked="draft.problemIds.includes(p.domainId)" @change="toggle(p.domainId)" />
              <span class="mono">{{ p.id }}</span> {{ p.title }}
            </label>
            <p v-if="!choices.length" class="empty-state">{{ available.size ? '没有匹配的题目' : '暂无可布置的题目' }}</p>
          </div>
          <small class="muted">仅显示已公开且标程就绪的题目。</small>
        </div>
      </fieldset>
      <footer class="actions">
        <button type="button" class="button button-secondary" :disabled="busy" @click="draft = undefined; error = ''">取消</button>
        <button type="submit" class="button button-primary" :disabled="busy || unavailable.length > 0">
          {{ busy ? '正在保存…' : draft.id === undefined ? '确认布置' : '保存修改' }}
        </button>
      </footer>
    </form>
    <section v-else-if="!loadFailed" class="content-panel">
      <header class="panel-toolbar"><h2>已布置的作业</h2><span>共 {{ rows.length }} 份</span></header>
      <p v-if="loading" class="loading-state">正在读取作业…</p>
      <p v-else-if="!rows.length && !error" class="empty-state">暂无作业，点击“布置作业”开始。</p>
      <article v-for="row in rows" :key="row.id">
        <div>
          <h3>{{ row.title }}</h3>
          <p>{{ new Date(row.startsAt).toLocaleString() }} 至 {{ new Date(row.endsAt).toLocaleString() }}</p>
          <small>{{ row.usernames.length }} 名学生 · {{ row.problemIds.length }} 道题</small>
        </div>
        <div class="actions">
          <template v-if="deleting === row.id">
            <span>撤回后学生将看不到这份作业。</span>
            <button class="button button-secondary" :disabled="busy" @click="deleting = undefined">取消</button>
            <button class="button button-danger" :disabled="busy" @click="withdraw(row.id)">确认撤回</button>
          </template>
          <template v-else>
            <button class="text-button" :disabled="busy" @click="edit(row)">编辑</button>
            <button class="text-button text-danger" :disabled="busy" @click="deleting = row.id">撤回</button>
          </template>
        </div>
      </article>
    </section>
  </div>
</template>

<style scoped>
.editor { display: grid; grid-template-columns: repeat(2,minmax(0,1fr)); gap: 24px; border: 0; min-width: 0; padding: 22px; }
.dates { display:grid; grid-template-columns: repeat(auto-fit,minmax(min(100%, 210px),1fr)); gap: 12px; }
.dates .form-field { min-width: 0; }
.picker { display:grid; gap:12px; align-content:start; }
.choices { max-height: 19rem; overflow-y:auto; border:1px solid var(--border); border-radius:var(--radius-md); }
.choices label { display:flex; align-items:center; gap:10px; padding:12px; cursor:pointer; overflow-wrap:anywhere; }
.choices label + label, article + article, footer { border-top:1px solid var(--border); }
.choices label:hover, .choices label:has(:checked) { background:var(--accent-soft); }
.choices input { accent-color:var(--accent); }
.mono { color:var(--accent-hover); }
.actions, article { display:flex; flex-wrap:wrap; align-items:center; gap:16px; }
footer.actions { justify-content:flex-end; padding:16px 22px; }
article { justify-content:space-between; padding:20px 22px; overflow-wrap:anywhere; }
article h3 { font-size:1.05rem; }
article p { color:var(--text-secondary); margin:8px 0; font-size:.9rem; }
article small { color:var(--text-tertiary); }
@media (max-width:800px) { .editor { grid-template-columns:minmax(0,1fr); padding:16px; } }
</style>
