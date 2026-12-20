<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { useAuthStore } from '../../stores/auth';
import { createProblemTag, createTagCategory, listManagedTags, setProblemTagActive, updateProblemTag } from '../../api/client';
import { useProblemTagCatalogStore } from '../../stores/problemTagCatalog';
import { tagCategories } from '../../components/problem/tagCategories';
import type { ManagedProblemTag, ManagedTagPage, ProblemTag } from '../../types';

const catalog = useProblemTagCatalogStore();
const auth = useAuthStore();
const router = useRouter();
const data = ref<ManagedTagPage>({ items: [], total: 0, page: 1, pageSize: 20, categoryCounts: {} });
const categories = computed(() => tagCategories(Object.keys(data.value.categoryCounts)));
const allCount = computed(() => Object.values(data.value.categoryCounts).reduce((sum, count) => sum + count, 0));
const pageSize = ref(20);
const pageCount = computed(() => Math.max(1, Math.ceil(data.value.total / data.value.pageSize)));
const jumpPage = ref(1);
const panel = ref<HTMLElement>();
let timer: ReturnType<typeof setTimeout> | undefined;
let request: AbortController | undefined;
let requestedPage = 1;
const categoryName = ref('');
const category = ref('');
const query = ref('');
const state = ref('all');
const loading = ref(true);
const error = ref('');
const notice = ref('');
const dialog = ref<HTMLDialogElement>();
const mode = ref<'新增' | '编辑' | '停用' | '启用' | '新增大类'>('新增');
const draft = ref<ProblemTag>({ code: '', category: 'ALGORITHM', displayName: '' });
const saving = ref(false);
const formError = ref('');
const editing = computed(() => mode.value === '新增' || mode.value === '编辑');

function cancelLoad() {
  clearTimeout(timer);
  request?.abort();
}

async function load(page = 1, scroll = false) {
  cancelLoad();
  requestedPage = page;
  const controller = new AbortController();
  request = controller;
  loading.value = true;
  error.value = '';
  try {
    const result = await listManagedTags({
      page, pageSize: pageSize.value, category: category.value, keyword: query.value.trim(),
      active: state.value === 'all' ? undefined : state.value === 'active'
    }, controller.signal);
    if (controller.signal.aborted) return;
    if (!Array.isArray(result?.items) || !result.categoryCounts) {
      throw new Error('题库服务尚未返回分页数据，请确认服务已更新后重试。');
    }
    data.value = result;
    jumpPage.value = result.page;
  } catch (reason) {
    if (controller.signal.aborted) return;
    error.value = reason instanceof Error ? reason.message : '知识点加载失败';
  } finally {
    if (!controller.signal.aborted) {
      loading.value = false;
      if (scroll) await nextTick(() => panel.value?.scrollIntoView({ block: 'start' }));
    }
  }
}

function searchSoon(event: Event) {
  if ((event as InputEvent).isComposing) return;
  cancelLoad();
  loading.value = true;
  timer = setTimeout(() => void load(), 300);
}

function selectCategory(value: string) {
  category.value = value;
  void load();
}

function reset() {
  category.value = '';
  query.value = '';
  state.value = 'all';
}

async function open(action: typeof mode.value, tag?: ManagedProblemTag) {
  draft.value = { code: tag?.code ?? '', displayName: tag?.displayName ?? '', category: tag?.category ?? (category.value || 'ALGORITHM') };
  mode.value = action;
  categoryName.value = '';
  notice.value = formError.value = '';
  await nextTick();
  dialog.value?.showModal();
}

async function submit() {
  if (saving.value) return;
  const tag = { ...draft.value, displayName: draft.value.displayName.trim(), code: draft.value.code.trim().toUpperCase() };
  const creatingCategory = mode.value === '新增大类';
  const name = creatingCategory ? categoryName.value.trim() : tag.displayName;
  if (!name) {
    formError.value = creatingCategory ? '请填写大类名称' : '请填写知识点名称';
    return;
  }
  saving.value = true;
  formError.value = '';
  try {
    let createdCode = '';
    if (creatingCategory) await createTagCategory(name);
    else if (mode.value === '新增') createdCode = await createProblemTag(tag);
    else if (mode.value === '编辑') await updateProblemTag(tag);
    else await setProblemTagActive(tag.code, mode.value === '启用');
    catalog.invalidate();
    dialog.value?.close();
    notice.value = '已' + mode.value + '“' + name + '”';
    if (createdCode) notice.value += '，编号为 ' + createdCode;
    if (creatingCategory || mode.value === '新增') {
      reset();
      category.value = creatingCategory ? name : tag.category;
    }
    await load(creatingCategory || mode.value === '新增' ? 1 : data.value.page);
  } catch (reason) {
    formError.value = reason instanceof Error ? reason.message : '保存失败，请重试';
  } finally {
    saving.value = false;
  }
}

watch(() => auth.sessionRevision, () => {
  dialog.value?.close();
  cancelLoad();
  data.value = { items: [], total: 0, page: 1, pageSize: 20, categoryCounts: {} };
  if (!auth.isTeacher) void router.replace({ path: '/login', query: { redirect: '/admin/problem-tags' } });
});
onMounted(load);
onUnmounted(cancelLoad);
</script>

<template>
  <div class="page-stack tag-admin">
    <header class="admin-page-header">
      <div>
        <RouterLink class="back-link" to="/admin/problems">← 返回题目管理</RouterLink>
        <h1>知识点管理</h1>
        <p class="page-subtitle">维护题库筛选、题目编辑和 AI 出题共用的知识点。</p>
      </div>
      <div class="header-actions-inline">
        <button class="button button-secondary" :disabled="loading || !!error" @click="open('新增大类')">新增大类</button>
        <button class="button button-primary" :disabled="loading || !!error" @click="open('新增')">新增知识点</button>
      </div>
    </header>
    <div v-if="notice" class="alert alert-success" role="status">{{ notice }}</div>
    <section ref="panel" class="content-panel" :aria-busy="loading">
        <div class="filters">
          <div class="tabs" aria-label="知识点分类" role="group">
            <button :aria-pressed="!category" @click="selectCategory('')">全部 <span>{{ allCount }}</span></button>
            <button v-for="[key, label] in categories" :key="key" :aria-pressed="category === key" @click="selectCategory(key)">
              {{ label }} <span>{{ data.categoryCounts[key] ?? 0 }}</span>
            </button>
          </div>
          <div class="search">
            <select v-model="state" aria-label="状态" @change="load()">
              <option value="all">全部状态</option><option value="active">已启用</option><option value="inactive">已停用</option>
            </select>
            <input v-model="query" type="search" maxlength="64" aria-label="搜索知识点" placeholder="搜索名称或编号"
              @input="searchSoon" @keydown.enter.prevent="load()" />
            <button class="text-button" @click="reset(); load()">重置</button>
          </div>
        </div>
        <div v-if="loading" class="table-loading" role="status">正在加载知识点…</div>
        <div v-else-if="error" class="empty-state" role="alert">
          {{ error }} <button class="button button-secondary" @click="load(requestedPage)">重新加载</button>
        </div>
        <div v-else-if="category && !query && state === 'all' && !data.total" class="empty-state">
          <strong>“{{ categories.get(category) }}”下暂无知识点</strong>
          <button class="text-button" @click="open('新增')">添加第一个知识点</button>
        </div>
        <div v-else-if="!data.total" class="empty-state">
          <strong>{{ query || state !== 'all' ? '没有匹配的知识点' : '暂无知识点' }}</strong>
          <button v-if="query || state !== 'all'" class="text-button" @click="reset(); load()">清除筛选</button>
          <span v-else>点击“新增知识点”创建第一项。</span>
        </div>
        <div v-else>
          <div v-if="pageCount > 1" class="page-summary">
            <span>第 {{ (data.page - 1) * data.pageSize + 1 }}–{{ (data.page - 1) * data.pageSize + data.items.length }} 项，共 {{ data.total }} 项</span>
            <button class="text-button" :disabled="data.page <= 1" aria-label="返回上一页" @click="load(data.page - 1)">‹</button>
            <span>{{ data.page }} / {{ pageCount }}</span>
            <button class="text-button" :disabled="data.page >= pageCount" aria-label="前往下一页" @click="load(data.page + 1)">›</button>
          </div>
        <table>
          <thead><tr><th>知识点</th><th>分类</th><th>关联题目</th><th>状态</th><th>操作</th></tr></thead>
          <tbody>
            <tr v-for="tag in data.items" :key="tag.code">
              <th scope="row">{{ tag.displayName }}<code>{{ tag.code }}</code></th>
              <td>{{ categories.get(tag.category) }}</td>
              <td>{{ tag.problemCount }} 题</td>
              <td><span class="status" :class="{ enabled: tag.active }">{{ tag.active ? '已启用' : '已停用' }}</span></td>
              <td>
                <button class="text-button" @click="open('编辑', tag)">编辑</button>
                <button class="text-button" :disabled="tag.active && tag.problemCount > 0"
                  :title="tag.active && tag.problemCount ? '请先解除题目关联' : undefined"
                  @click="open(tag.active ? '停用' : '启用', tag)">{{ tag.active ? '停用' : '启用' }}</button>
              </td>
            </tr>
          </tbody>
        </table>
        <footer>
          <span>共 {{ data.total }} 项</span>
          <nav aria-label="知识点分页">
            <select v-model.number="pageSize" aria-label="每页条数" @change="load(1, true)">
              <option v-for="size in [10, 20, 50, 100]" :key="size" :value="size">{{ size }} 条/页</option>
            </select>
            <button class="button button-secondary" :disabled="data.page <= 1" @click="load(data.page - 1, true)">上一页</button>
            <form class="jump" @submit.prevent="load(jumpPage, true)">
              <input v-model.number="jumpPage" aria-label="页码" type="number" required min="1" :max="pageCount" />
              <span>/ {{ pageCount }} 页</span>
              <button class="text-button">跳转</button>
            </form>
            <button class="button button-secondary" :disabled="data.page >= pageCount" @click="load(data.page + 1, true)">下一页</button>
          </nav>
          <small>已关联题目或 AI 出题任务的知识点无法停用。</small>
        </footer>
        </div>
    </section>
    <dialog ref="dialog" aria-labelledby="tag-title" @cancel="saving && $event.preventDefault()">
      <form @submit.prevent="submit">
        <h2 id="tag-title">{{ mode === '新增大类' ? mode : mode + '知识点' }}</h2>
        <label v-if="mode === '新增大类'">大类名称
          <input v-model="categoryName" required maxlength="32" placeholder="例如，数学" autofocus />
        </label>
        <template v-else-if="editing">
          <label>名称<input v-model="draft.displayName" required maxlength="64" placeholder="例如，动态规划" autofocus /></label>
          <label>分类<select v-model="draft.category">
            <option v-for="[key, label] in categories" :key="key" :value="key">{{ label }}</option>
          </select></label>
          <label>{{ mode === '新增' ? '编号（选填）' : '编号' }}
            <input v-model="draft.code" maxlength="64" pattern="\s*(?:[A-Za-z0-9_\-]{2,64})?\s*"
              :readonly="mode === '编辑'" placeholder="留空自动生成" />
            <small>{{ mode === '新增' ? '手动填写时可用 2 至 64 位英文字母、数字、下划线或短横线。字母自动转为大写，创建后不可更改。' : '编号不可更改。修改名称和分类会同步影响关联题目。' }}</small>
          </label>
        </template>
        <p v-else>确认{{ mode }}“{{ draft.displayName }}”吗？{{ mode === '停用' ? '停用后将从知识点选择列表中隐藏，可随时重新启用。' : '启用后将重新出现在知识点选择列表中。' }}</p>
        <div v-if="formError" class="alert alert-error" role="alert">{{ formError }}</div>
        <div class="dialog-actions">
          <button type="button" class="button button-secondary" :disabled="saving" @click="dialog?.close()">取消</button>
          <button class="button button-primary" :disabled="saving">{{ saving ? '处理中…' : editing || mode === '新增大类' ? '保存' : '确认' + mode }}</button>
        </div>
      </form>
    </dialog>
  </div>
</template>

<style scoped>
.tag-admin h1 { font-size: 2rem; margin: .35rem 0; }
.tag-admin .page-subtitle { font-size: .95rem; }
.tag-admin .button-primary { background: var(--accent-hover); }
.filters, .tabs, .search { display: flex; align-items: center; gap: .5rem; }
.filters { justify-content: space-between; padding: 1rem 1.25rem; flex-wrap: wrap; gap: 1rem; }
.tabs { flex-wrap: wrap; }
.tabs button, td:nth-child(2), .empty-state { overflow-wrap: anywhere; max-width: 100%; }
form label { min-width: 0; }
.tabs button { background: transparent; color: var(--text-secondary); padding: .45rem .65rem; border-radius: var(--radius-sm); border: none; }
.tabs button:hover, .tabs button[aria-pressed=true] { color: var(--accent-hover); background: var(--accent-soft); }
.tabs span { font-size: .8rem; margin-left: .2rem; }
input, select { min-width: 0; background: var(--surface-0); color: inherit; border: 1px solid var(--border-strong); padding: .55rem .7rem; border-radius: var(--radius-sm); }
input:read-only { background: var(--surface-2); }
table { width: 100%; border-collapse: collapse; text-align: left; font-size: var(--text-sm); }
th, td { padding: .85rem 1.25rem; border-block: 1px solid var(--border); }
thead, tbody tr:hover { background: var(--surface-1); }
thead, code, footer, small, .status { color: var(--text-secondary); }
tbody th { width: 36%; overflow-wrap: anywhere; }
code { display: block; margin-top: .2rem; font-weight: 400; font-size: .78rem; }
tr > :last-child { text-align: right; white-space: nowrap; }
button + .text-button { margin-left: 1rem; }
.text-button:disabled { color: var(--text-muted); cursor: not-allowed; }
.status::before { content: ''; display: inline-block; width: .45rem; height: .45rem; border-radius: 50%; background: currentColor; margin-right: .4rem; }
.enabled { color: #087652; }
footer { padding: 1rem 1.25rem; font-size: .82rem; }
.content-panel { scroll-margin-top: 5rem; }
.page-summary { display: flex; align-items: center; gap: .4rem; padding: .4rem 1.25rem; border-top: 1px solid var(--border); color: var(--text-secondary); font-size: .82rem; }
.page-summary span:first-child { margin-right: auto; }
.page-summary button { font-size: 1.3rem; width: 2rem; line-height: 2rem; }
footer, footer nav, form.jump { display: flex; align-items: center; flex-wrap: wrap; gap: .65rem; }
footer { justify-content: space-between; }
footer small { flex-basis: 100%; font-size: inherit; }
.jump input { width: 4.5rem; }
.search button { white-space: nowrap; }
dialog { margin: auto; background: var(--surface-0); color: inherit; width: min(28rem, 92vw); padding: 1.5rem; border: 0; border-radius: var(--radius-lg); box-shadow: var(--shadow-lg); overflow-wrap: anywhere; }
dialog::backdrop { background: rgb(15 23 42 / 45%); }
form, label { display: grid; gap: 1rem; }
label { gap: .4rem; font-size: var(--text-sm); }
h2, p { margin: 0; }
@media (max-width: 740px) {
  .search { width: 100%; }
  .search input { flex: 1; width: 0; }
  .tabs { gap: .15rem; }
  .tabs button { padding: .35rem; }
  thead { display: none; }
  table, tbody { display: block; }
  tr { display: grid; grid-template-columns: auto auto 1fr; align-items: center; gap: .6rem; padding: 1rem; border-top: 1px solid var(--border); }
  th, td { border: none; padding: 0; }
  tbody th { grid-column: 1 / 3; width: auto; }
  td:last-child { grid-column: 3; grid-row: 1; }
  td:nth-child(4) { text-align: right; }
}
</style>
