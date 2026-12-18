<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue';
import { RouterLink, useRoute, useRouter } from 'vue-router';
import { listMySubmissions } from '../../api/client';
import VerdictBadge from '../../components/submission/VerdictBadge.vue';
import { languageLabel } from '../../editor/codeTemplates';
import { judgingLanguages } from '../../types';
import type { Language, MySubmissionPage, SubmissionStatus, Verdict } from '../../types';

const route = useRoute();
const router = useRouter();

const PAGE_SIZES = [20, 50, 100];
const DEFAULT_PAGE_SIZE = 20;

/** 与后端一致的状态与结果白名单；地址栏里的其他值一律回落默认，后端仍会独立校验。 */
const VERDICTS: Verdict[] = [
  'PENDING',
  'ACCEPTED',
  'WRONG_ANSWER',
  'COMPILE_ERROR',
  'RUNTIME_ERROR',
  'TIME_LIMIT_EXCEEDED',
  'MEMORY_LIMIT_EXCEEDED',
  'SYSTEM_ERROR'
];

const STATUS_LABELS: Record<SubmissionStatus, string> = {
  WAITING_REJUDGE: '等待重测生效',
  WAITING_DISPATCH: '等待派发',
  RETRY_PENDING: '等待重试',
  QUEUED: '排队中',
  COMPILING: '编译中',
  RUNNING: '运行中',
  FINISHED: '已完成',
  FAILED: '评测失败'
};

const VERDICT_LABELS: Record<Verdict, string> = {
  PENDING: '等待评测',
  ACCEPTED: '通过',
  WRONG_ANSWER: '答案错误',
  COMPILE_ERROR: '编译错误',
  RUNTIME_ERROR: '运行错误',
  TIME_LIMIT_EXCEEDED: '超出时间限制',
  MEMORY_LIMIT_EXCEEDED: '超出内存限制',
  SYSTEM_ERROR: '系统错误'
};

// 表单是草稿状态：输入不触发请求，只有“查询”或回车才把它应用为地址栏条件。
const draftProblemId = ref('');
const draftLanguage = ref<Language | ''>('');
const draftVerdict = ref<Verdict | ''>('');

const page = ref<MySubmissionPage | null>(null);
const loading = ref(true);
const error = ref('');
/**
 * 请求序号：只有最后一次请求允许写回结果。快速切换筛选或翻页时，先发出的慢响应
 * 不能覆盖后发出的结果。
 */
let requestSequence = 0;
let disposed = false;

/** 地址栏是已应用条件的唯一来源，非法值就地回落默认。 */
function parsePositiveInt(value: unknown, fallback: number, max: number) {
  const raw = Array.isArray(value) ? value[0] : value;
  if (typeof raw !== 'string' || !/^\d+$/.test(raw)) return fallback;
  const parsed = Number(raw);
  return parsed >= 1 && parsed <= max ? parsed : fallback;
}

const appliedPage = computed(() => parsePositiveInt(route.query.page, 1, Number.MAX_SAFE_INTEGER));
const appliedPageSize = computed(() => {
  const raw = Array.isArray(route.query.pageSize) ? route.query.pageSize[0] : route.query.pageSize;
  const parsed = Number(raw);
  // 页容量只接受 20/50/100，其余（含 101 这类超限值）按默认处理，避免出现后端不认的页长。
  return PAGE_SIZES.includes(parsed) ? parsed : DEFAULT_PAGE_SIZE;
});
const appliedProblemId = computed(() => {
  const raw = Array.isArray(route.query.problemId) ? route.query.problemId[0] : route.query.problemId;
  const trimmed = typeof raw === 'string' ? raw.trim() : '';
  return trimmed.length > 0 && trimmed.length <= 64 ? trimmed : '';
});
const appliedLanguage = computed<Language | ''>(() => {
  const raw = Array.isArray(route.query.language) ? route.query.language[0] : route.query.language;
  return judgingLanguages.includes(raw as Language) ? (raw as Language) : '';
});
const appliedVerdict = computed<Verdict | ''>(() => {
  const raw = Array.isArray(route.query.verdict) ? route.query.verdict[0] : route.query.verdict;
  return VERDICTS.includes(raw as Verdict) ? (raw as Verdict) : '';
});

const hasFilter = computed(() => Boolean(appliedProblemId.value || appliedLanguage.value || appliedVerdict.value));
const total = computed(() => page.value?.total ?? 0);
const totalPages = computed(() => page.value?.totalPages ?? 0);
const items = computed(() => page.value?.items ?? []);
/** 零条记录时不显示“第 1 / 0 页”，直接隐藏页码导航。 */
const showPager = computed(() => total.value > 0 && totalPages.value > 1);
const busy = computed(() => loading.value);

/** 当前地址栏条件对应的查询串，详情返回链接要原样带上它。 */
const currentQuery = computed(() => {
  const query: Record<string, string> = {};
  if (appliedPage.value !== 1) query.page = String(appliedPage.value);
  if (appliedPageSize.value !== DEFAULT_PAGE_SIZE) query.pageSize = String(appliedPageSize.value);
  if (appliedProblemId.value) query.problemId = appliedProblemId.value;
  if (appliedLanguage.value) query.language = appliedLanguage.value;
  if (appliedVerdict.value) query.verdict = appliedVerdict.value;
  return query;
});

function formatDate(value: string) {
  const parsed = new Date(value);
  return Number.isNaN(parsed.getTime()) ? '—' : parsed.toLocaleString('zh-CN', { hour12: false });
}

/** 运行阶段尚未结束时展示阶段名；终态才用实际评测结果。 */
function statusLabel(status: SubmissionStatus, verdict: Verdict) {
  return status === 'FINISHED' || status === 'FAILED' ? VERDICT_LABELS[verdict] : STATUS_LABELS[status];
}

function detailLink(submissionId: number) {
  return { path: `/submissions/${submissionId}`, query: { returnTo: route.fullPath } };
}

/**
 * 条件变化走地址栏，条件没变就直接重发。
 * Vue Router 把“导航到完全相同的位置”判定为重复导航并跳过，watcher 不会触发，
 * 所以重复点击“查询”必须自己发起请求，否则按钮看起来没反应。
 */
function navigateTo(query: Record<string, string>) {
  const current = currentQuery.value;
  const keys = new Set([...Object.keys(query), ...Object.keys(current)]);
  const identical = [...keys].every((key) => query[key] === current[key]);
  if (identical) {
    void load();
    return;
  }
  void router.push({ path: '/submissions', query });
}

async function load() {
  const requestId = ++requestSequence;
  loading.value = true;
  error.value = '';
  // 开始新查询时清空旧表格：把上一次的结果留在屏幕上会被误读成本次筛选的结果。
  page.value = null;
  try {
    const data = await listMySubmissions({
      page: appliedPage.value,
      pageSize: appliedPageSize.value,
      problemId: appliedProblemId.value || undefined,
      language: appliedLanguage.value || undefined,
      verdict: appliedVerdict.value || undefined
    });
    if (requestId !== requestSequence || disposed) return;
    // 总数大于零但请求页越界（筛选变窄后仍停在旧页码）：回到最后一页重新请求。
    if (data.total > 0 && data.totalPages > 0 && appliedPage.value > data.totalPages) {
      await navigateTo({ ...currentQuery.value, page: String(data.totalPages) });
      return;
    }
    page.value = data;
  } catch (reason) {
    if (requestId !== requestSequence || disposed) return;
    error.value = reason instanceof Error ? reason.message : '提交记录加载失败';
  } finally {
    if (requestId === requestSequence && !disposed) loading.value = false;
  }
}

/** 表单草稿 → 地址栏。查询始终回到第一页。 */
function applyFilters() {
  const query: Record<string, string> = {};
  if (appliedPageSize.value !== DEFAULT_PAGE_SIZE) query.pageSize = String(appliedPageSize.value);
  const problemId = draftProblemId.value.trim();
  if (problemId) query.problemId = problemId;
  if (draftLanguage.value) query.language = draftLanguage.value;
  if (draftVerdict.value) query.verdict = draftVerdict.value;
  void navigateTo(query);
}

/** 重置清空筛选并恢复默认页长，但保留草稿与地址栏一致。 */
function resetFilters() {
  draftProblemId.value = '';
  draftLanguage.value = '';
  draftVerdict.value = '';
  void navigateTo({});
}

function changePageSize(event: Event) {
  const value = (event.target as HTMLSelectElement).value;
  const query = { ...currentQuery.value };
  if (value === String(DEFAULT_PAGE_SIZE)) delete query.pageSize;
  else query.pageSize = value;
  delete query.page;
  void navigateTo(query);
}

function changePage(nextPage: number) {
  if (nextPage < 1 || nextPage > totalPages.value || nextPage === appliedPage.value) return;
  void navigateTo({ ...currentQuery.value, page: String(nextPage) });
}

/** 刷新按当前已应用条件重发，不采用尚未查询的草稿。 */
function refresh() {
  void load();
}

/**
 * 草稿与地址栏同步：直接访问、刷新或浏览器前进后退时，把地址栏条件填回表单。
 * immediate 只做同步，不发请求——首次加载与每次条件变化都由同一个 watch 负责。
 */
watch([appliedProblemId, appliedLanguage, appliedVerdict], ([problemId, language, verdict]) => {
  draftProblemId.value = problemId;
  draftLanguage.value = language;
  draftVerdict.value = verdict;
}, { immediate: true });

// 单一查询入口：首次进入、条件变化（含翻页、页长、前进后退）都经由它触发。
watch(
  [appliedPage, appliedPageSize, appliedProblemId, appliedLanguage, appliedVerdict],
  () => void load(),
  { immediate: true }
);

/** 地址栏出现非法参数时就地规范化，保持地址栏与页面显示一致。 */
watch(
  [() => route.path, () => route.query.page, () => route.query.pageSize, () => route.query.problemId,
    () => route.query.language, () => route.query.verdict],
  () => {
    if (route.path !== '/submissions') return;
    const normalized: Record<string, string> = {};
    if (appliedPage.value !== 1) normalized.page = String(appliedPage.value);
    if (appliedPageSize.value !== DEFAULT_PAGE_SIZE) normalized.pageSize = String(appliedPageSize.value);
    if (appliedProblemId.value) normalized.problemId = appliedProblemId.value;
    if (appliedLanguage.value) normalized.language = appliedLanguage.value;
    if (appliedVerdict.value) normalized.verdict = appliedVerdict.value;
    const current = route.query as Record<string, unknown>;
    // 规范化是幂等的：替换后的地址栏再次进入这里时一定相等，不会形成 replace 循环。
    const same = Object.keys(normalized).length === Object.keys(current).length
      && Object.entries(normalized).every(([key, value]) => current[key] === value);
    if (!same) void router.replace({ path: '/submissions', query: normalized });
  },
  { immediate: true }
);

onBeforeUnmount(() => {
  // 卸载后到达的响应不得再写状态。
  disposed = true;
  requestSequence += 1;
});
</script>

<template>
  <div class="page-stack my-submissions-page">
    <section class="home-intro">
      <div>
        <p class="page-kicker">提交记录</p>
        <h1>我的提交</h1>
        <p class="page-subtitle">查看你的历史代码提交与评测结果。</p>
      </div>
      <!-- 空态之外也给一个回题库的入口，省得用户只能靠导航栏。 -->
      <RouterLink to="/" class="button button-secondary">去题库做题</RouterLink>
    </section>

    <section class="content-panel">
      <div class="panel-toolbar">
        <div><h2>记录筛选</h2><p>题目编号精确匹配，语言和结果相互独立。</p></div>
        <button type="button" class="button button-secondary" :disabled="busy" @click="refresh">{{ busy ? '刷新中...' : '刷新' }}</button>
      </div>
      <form class="my-submissions-filters" @submit.prevent="applyFilters">
        <label class="search-box"><span class="sr-only">题目编号</span><input v-model="draftProblemId" type="search" placeholder="题目编号，例如 a-plus-b" maxlength="64" /></label>
        <label class="select-field"><span>语言</span><select v-model="draftLanguage"><option value="">全部语言</option><option v-for="item in judgingLanguages" :key="item" :value="item">{{ languageLabel(item) }}</option></select></label>
        <label class="select-field"><span>结果</span><select v-model="draftVerdict"><option value="">全部结果</option><option v-for="verdict in VERDICTS" :key="verdict" :value="verdict">{{ VERDICT_LABELS[verdict] }}</option></select></label>
        <div class="filter-actions">
          <button type="submit" class="button button-primary" :disabled="busy">查询</button>
          <button type="button" class="button button-secondary" :disabled="busy" @click="resetFilters">重置</button>
        </div>
      </form>
    </section>

    <section class="content-panel">
      <div class="panel-toolbar panel-toolbar-compact">
        <div><h2>提交记录</h2><p>共 {{ total }} 条匹配记录</p></div>
        <span v-if="total > 0" class="panel-count">第 {{ appliedPage }} / {{ totalPages }} 页</span>
      </div>

      <div v-if="loading" class="table-loading">正在加载提交记录…</div>

      <div v-else-if="error" class="empty-state">
        <strong>提交记录加载失败</strong>
        <span>{{ error }}</span>
        <button type="button" class="button button-secondary" @click="refresh">重试</button>
      </div>

      <div v-else-if="items.length === 0 && hasFilter" class="empty-state">
        <strong>没有符合条件的提交</strong>
        <span>试试放宽筛选条件，或重置后查看全部记录。</span>
        <button type="button" class="button button-secondary" :disabled="busy" @click="resetFilters">重置筛选</button>
      </div>

      <div v-else-if="items.length === 0" class="empty-state">
        <strong>还没有提交记录</strong>
        <span>去题库选一道题并提交代码后，结果会显示在这里。</span>
      </div>

      <template v-else>
        <div class="oj-table-wrap">
          <table class="my-submissions-table">
            <thead>
              <tr><th>提交编号</th><th>题目编号</th><th>语言</th><th>提交时间</th><th>状态 / 结果</th><th>操作</th></tr>
            </thead>
            <tbody>
              <tr v-for="item in items" :key="item.submissionId">
                <td class="mono">#{{ item.submissionId }}</td>
                <td class="mono">{{ item.problemId }}</td>
                <td>{{ languageLabel(item.language) }}</td>
                <td><time :datetime="item.createdAt">{{ formatDate(item.createdAt) }}</time></td>
                <td>
                  <VerdictBadge v-if="item.status === 'FINISHED' || item.status === 'FAILED'" :verdict="item.verdict" />
                  <span v-else class="submission-stage">{{ statusLabel(item.status, item.verdict) }}</span>
                </td>
                <td><RouterLink class="text-button" :to="detailLink(item.submissionId)">查看详情</RouterLink></td>
              </tr>
            </tbody>
          </table>
        </div>

        <div class="my-submissions-pager">
          <label class="select-field"><span>每页</span>
            <select :value="String(appliedPageSize)" :disabled="busy" @change="changePageSize">
              <option v-for="size in PAGE_SIZES" :key="size" :value="String(size)">{{ size }}</option>
            </select>
          </label>
          <span v-if="showPager">第 {{ appliedPage }} / {{ totalPages }} 页，共 {{ total }} 条</span>
          <span v-else>共 {{ total }} 条</span>
          <div v-if="showPager" class="pager-actions">
            <button type="button" class="button button-secondary" :disabled="busy || appliedPage <= 1" @click="changePage(appliedPage - 1)">上一页</button>
            <button type="button" class="button button-secondary" :disabled="busy || appliedPage >= totalPages" @click="changePage(appliedPage + 1)">下一页</button>
          </div>
        </div>
      </template>
    </section>
  </div>
</template>

<style scoped>
.my-submissions-filters {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 14px;
  padding: 18px 22px;
  border-bottom: 1px solid var(--border);
  background: var(--surface-1);
}

.filter-actions {
  display: flex;
  gap: 10px;
  margin-left: auto;
}

/* .empty-state 是 place-items:center 的网格，按钮会被拉伸到整行宽。 */
.empty-state > .button {
  justify-self: center;
  margin-top: 6px;
}

@media (max-width: 720px) {
  .home-intro {
    flex-direction: column;
    align-items: flex-start;
  }
}

/* 只有表格容器横向滚动，页面本身不产生横向溢出。 */
.my-submissions-table {
  min-width: 760px;
  width: 100%;
  border-collapse: collapse;
}

.my-submissions-table th,
.my-submissions-table td {
  padding: 14px 22px;
  text-align: left;
  border-bottom: 1px solid var(--border);
  font-size: var(--text-sm);
  color: var(--text-secondary);
  white-space: nowrap;
}

.my-submissions-table th {
  background: var(--surface-2);
  font-size: var(--text-xs);
  font-weight: 700;
  text-transform: uppercase;
  letter-spacing: 0.04em;
  color: var(--text-tertiary);
}

.my-submissions-table tbody tr:last-child td {
  border-bottom: none;
}

.my-submissions-table tbody tr:hover {
  background: var(--surface-1);
}

.submission-stage {
  display: inline-flex;
  align-items: center;
  padding: 3px 10px;
  border-radius: var(--radius-full);
  background: var(--surface-2);
  border: 1px solid var(--border);
  font-size: var(--text-xs);
  color: var(--text-secondary);
}

.my-submissions-pager {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 16px;
  padding: 16px 22px;
  border-top: 1px solid var(--border);
  font-size: var(--text-sm);
  color: var(--text-tertiary);
}

.pager-actions {
  display: flex;
  gap: 10px;
  margin-left: auto;
}

@media (max-width: 720px) {
  .my-submissions-filters,
  .my-submissions-pager {
    flex-direction: column;
    align-items: stretch;
  }

  .filter-actions,
  .pager-actions {
    margin-left: 0;
  }

  .pager-actions .button {
    flex: 1;
  }
}
</style>
