<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, toRefs, watch } from 'vue';
import { RouterLink, useRoute, useRouter } from 'vue-router';
import { createContest, errorMessage, getContestOperation, getManagedContest, listManagedProblems, listProblemTestCases, updateContest } from '../../api/client';
import { contestOperationMessage, contestOperationPending } from '../../utils/contestOperations';
import type { ContestAdmin, ContestOperation, ContestStatus, ProblemAdminSummary, SaveContestRequest } from '../../types';

import { emptyContestForm, useContestDrafts } from '../../stores/contestDrafts';
import { useAuthStore } from '../../stores/auth';

const drafts = useContestDrafts();
const auth = useAuthStore();
const route = useRoute();
const router = useRouter();
const contestId = computed(() => (typeof route.params.contestId === 'string' ? route.params.contestId : ''));
const isEditing = computed(() => contestId.value !== '');

const form = reactive(emptyContestForm());
const { title, description, scoringMode, startAt, endAt, registrationStartAt,
  registrationEndAt, freezeAt, problemsPublic, rows } = toRefs(form);
const draftKey = computed(() => auth.user ? `contest-draft:${auth.user.userId}:${contestId.value || 'new'}` : '');
let baseline = emptyContestForm();
const hasDraft = ref(false);
const status = ref<ContestStatus>('DRAFT');
const originalEndAt = ref('');
/** 保留后端原始时间串，未改动的字段按原值提交，避免 datetime-local 丢失秒。 */
const originalTimes = ref({ startAt: '', endAt: '', registrationStartAt: '', registrationEndAt: '' });
const availableProblems = ref<ProblemAdminSummary[]>([]);
/** 具备至少一个 hidden 测试点的题目 key；选择器只列这些题。 */
const hiddenReadyIds = ref<Set<string>>(new Set());
const selectedKey = ref('');
const loading = ref(false);
const saving = ref(false);
const error = ref('');
const message = ref('');
let requestSequence = 0;
const operation = ref<ContestOperation | null>();
const metadataAvailable = ref(true);
const operationPending = computed(() => contestOperationPending(operation.value));
let pollTimer: ReturnType<typeof setTimeout> | undefined;
let disposed = false;
let saveIntent: { content: string; key: string } | undefined;

const cancelled = computed(() => status.value === 'CANCELLED');
const published = computed(() => status.value === 'PUBLISHED');
const frozen = computed(() => published.value || cancelled.value || operationPending.value || !metadataAvailable.value);
const problemTitles = computed(() => new Map(availableProblems.value.map((problem) => [problem.id, problem.title])));
const selectableProblems = computed(() => availableProblems.value.filter((problem) => problem.referenceReady && hiddenReadyIds.value.has(problem.id) && !rows.value.some((row) => row.problemKey === problem.id)));

const persistDraft = () => {
  if (loading.value || !draftKey.value || !metadataAvailable.value || cancelled.value || operationPending.value) return;
  const changes = Object.fromEntries(Object.entries(form).filter(([field, value]) =>
    JSON.stringify(value) !== JSON.stringify(baseline[field as keyof typeof form])));
  hasDraft.value = Object.keys(changes).length > 0 || Boolean(saveIntent);
  drafts.write(draftKey.value, hasDraft.value ? { changes: JSON.parse(JSON.stringify(changes)), intent: saveIntent } : undefined);
};
watch(form, persistDraft, { flush: 'sync' });

function toLocalInput(value: string) {
  if (!value) return '';
  return value.length >= 16 ? value.slice(0, 16) : value;
}

/** 未改动的时间字段直接沿用后端原值，其余情况补全秒。 */
function resolveApiTime(input: string, originalRaw: string) {
  return originalRaw && input === toLocalInput(originalRaw) ? originalRaw : toApiTime(input);
}

function toApiTime(value: string) {
  const trimmed = value.trim();
  if (!trimmed) return '';
  return trimmed.length === 16 ? `${trimmed}:00` : trimmed;
}

function moveRow(index: number, offset: number) {
  const target = index + offset;
  if (target < 0 || target >= rows.value.length) return;
  const list = [...rows.value];
  const [row] = list.splice(index, 1);
  list.splice(target, 0, row);
  rows.value = list;
}

function addProblem() {
  const key = selectedKey.value;
  if (!key || rows.value.some((row) => row.problemKey === key)) return;
  rows.value = [...rows.value, { problemKey: key, score: 100 }];
  selectedKey.value = '';
}

function removeProblem(index: number) {
  rows.value = rows.value.filter((_, current) => current !== index);
}

function problemTitle(key: string) {
  return problemTitles.value.get(key) ?? key;
}

function validate(): string {
  if (!title.value.trim()) return '请填写竞赛标题。';
  if (!startAt.value) return '请选择竞赛开始时间。';
  if (!endAt.value) return '请选择竞赛结束时间。';
  if (!registrationStartAt.value) return '请选择报名开始时间。';
  if (!registrationEndAt.value) return '请选择报名结束时间。';
  const start = new Date(startAt.value);
  const end = new Date(endAt.value);
  const registrationStart = new Date(registrationStartAt.value);
  const registrationEnd = new Date(registrationEndAt.value);
  if (end <= start) return '竞赛结束时间必须晚于开始时间。';
  if (registrationEnd <= registrationStart) return '报名结束时间必须晚于报名开始时间。';
  if (registrationEnd > end) return '报名结束时间不能晚于竞赛结束时间。';
  const freeze = freezeAt.value ? new Date(freezeAt.value) : null;
  if (freeze && (freeze < start || freeze >= end)) return '封榜时间必须落在竞赛开始到结束之间（含开始、不含结束）。';
  // 草稿允许零题，发布时才由后端校验至少一题。
  if (published.value && rows.value.length === 0) return '已发布竞赛至少需要一道赛题。';
  if (published.value && originalEndAt.value && end < new Date(originalEndAt.value)) {
    return '已发布竞赛的结束时间只能延后，不能提前。';
  }
  if (scoringMode.value === 'IOI') {
    for (const row of rows.value) {
      if (!Number.isInteger(row.score) || row.score <= 0 || row.score > 100000) {
        return `题目“${problemTitle(row.problemKey)}”的分值必须是 1 到 100000 之间的正整数。`;
      }
    }
  }
  return '';
}


/** 题目必须同时具备可用标程与至少一个隐藏测试点才能加入竞赛。 */
async function loadHiddenReadyIds(problems: ProblemAdminSummary[]) {
  const ready = new Set<string>();
  await Promise.all(problems.map(async (problem) => {
    if (!problem.referenceReady) return;
    try {
      const cases = await listProblemTestCases(problem.id);
      if (cases.some((testCase) => !testCase.sample)) ready.add(problem.id);
    } catch {
      // 读取测试点失败时保守地不把该题列为可选题。
    }
  }));
  hiddenReadyIds.value = ready;
}

async function load() {
  clearTimeout(pollTimer);
  const requestId = ++requestSequence;
  loading.value = true;
  Object.assign(form, emptyContestForm());
  selectedKey.value = '';
  saveIntent = undefined;
  hasDraft.value = false;
  metadataAvailable.value = !isEditing.value;
  originalTimes.value = { startAt: '', endAt: '', registrationStartAt: '', registrationEndAt: '' };
  originalEndAt.value = '';
  status.value = 'DRAFT';
  operation.value = null;
  error.value = '';
  message.value = '';
  try {
    const [managed, choices] = await Promise.allSettled([
      isEditing.value ? getManagedContest(contestId.value) : Promise.resolve(null), listManagedProblems()
    ]);
    if (requestId !== requestSequence) return;
    if (managed.status === 'rejected') throw managed.reason;
    if (managed.value) applyContest(managed.value);
    else { status.value = 'DRAFT'; operation.value = null; }
    baseline = JSON.parse(JSON.stringify(form));
    const draft = draftKey.value && drafts.read(draftKey.value);
    if (draft && !cancelled.value && !operationPending.value && metadataAvailable.value) {
      const changes = { ...draft.changes };
      if (published.value) {
        delete changes.startAt;
        delete changes.rows;
        delete changes.scoringMode;
      }
      Object.assign(form, changes);
      saveIntent = draft.intent;
      hasDraft.value = true;
    }
    if (choices.status === 'fulfilled') {
      availableProblems.value = choices.value.filter((problem) => !problem.archived && problem.publicationStatus === 'PUBLISHED');
      await loadHiddenReadyIds(availableProblems.value);
    } else error.value = '题库暂不可用；已受理的操作会在服务恢复后继续。';
  } catch (reason) {
    if (requestId !== requestSequence) return;
    const draft = draftKey.value && drafts.read(draftKey.value);
    if (draft && !metadataAvailable.value) {
      Object.assign(form, draft.changes);
      hasDraft.value = true;
    }
    error.value = errorMessage(reason, '竞赛数据加载失败');
  } finally {
    if (requestId === requestSequence) { loading.value = false; schedulePoll(); }
  }
}

function applyContest(contest: ContestAdmin) {
  operation.value = contest.operation;
  metadataAvailable.value = contest.problemMetadataAvailable !== false;
  title.value = contest.title;
  description.value = contest.description ?? '';
  scoringMode.value = contest.scoringMode;
  startAt.value = toLocalInput(contest.startAt);
  endAt.value = toLocalInput(contest.endAt);
  registrationStartAt.value = toLocalInput(contest.registrationStartAt);
  registrationEndAt.value = toLocalInput(contest.registrationEndAt);
  freezeAt.value = toLocalInput(contest.freezeAt ?? '');
  originalEndAt.value = toLocalInput(contest.endAt);
  problemsPublic.value = Boolean(contest.problemsPublic);
  originalTimes.value = {
    startAt: contest.startAt,
    endAt: contest.endAt,
    registrationStartAt: contest.registrationStartAt,
    registrationEndAt: contest.registrationEndAt
  };
  status.value = contest.status;
  rows.value = contest.problems
    .slice()
    .sort((left, right) => left.orderIndex - right.orderIndex)
    .map((problem) => ({ problemKey: problem.problemKey, score: problem.score }));
}

function schedulePoll() {
  clearTimeout(pollTimer);
  if (!disposed && operationPending.value) pollTimer = setTimeout(() => void pollOperation(), 1500);
}

async function pollOperation() {
  const current = operation.value;
  const id = contestId.value;
  if (!current || !id) return;
  try {
    const next = await getContestOperation(id, current.operationId);
    if (disposed || id !== contestId.value || current.operationId !== operation.value?.operationId) return;
    operation.value = next;
    if (!contestOperationPending(next)) {
      await load();
      message.value = contestOperationMessage(next);
    }
  } catch (reason) { error.value = errorMessage(reason, '操作状态暂不可用，稍后继续刷新。'); }
  finally { schedulePoll(); }
}

async function save() {
  if (saving.value || cancelled.value || operationPending.value || !metadataAvailable.value) return;
  const validationError = validate();
  if (validationError) {
    error.value = validationError;
    message.value = '';
    return;
  }
  saving.value = true;
  error.value = '';
  message.value = '';
  const payload: SaveContestRequest = {
    title: title.value.trim(),
    description: description.value,
    scoringMode: scoringMode.value,
    startAt: resolveApiTime(startAt.value, originalTimes.value.startAt),
    endAt: resolveApiTime(endAt.value, originalTimes.value.endAt),
    registrationStartAt: resolveApiTime(registrationStartAt.value, originalTimes.value.registrationStartAt),
    registrationEndAt: resolveApiTime(registrationEndAt.value, originalTimes.value.registrationEndAt),
    freezeAt: freezeAt.value ? toApiTime(freezeAt.value) : undefined,
    problemsPublic: problemsPublic.value,
    problems: rows.value.map((row) => (
      scoringMode.value === 'IOI' ? { problemKey: row.problemKey, score: row.score } : { problemKey: row.problemKey, score: 1 }
    ))
  };
  const content = JSON.stringify([contestId.value, payload]);
  if (!saveIntent || saveIntent.content !== content) saveIntent = { content, key: crypto.randomUUID() };
  payload.operationId = saveIntent.key;
  persistDraft();
  const submittedKey = draftKey.value;
  const finishSave = () => {
    drafts.write(submittedKey);
    return !disposed && submittedKey === draftKey.value;
  };
  try {
    if (isEditing.value) {
      const result = await updateContest(contestId.value, payload);
      if (!finishSave()) return;
      saveIntent = undefined;
      operation.value = result.operation;
      await load();
      message.value = contestOperationMessage(result.operation);
    } else {
      const created = await createContest(payload);
      if (!finishSave()) return;
      saveIntent = undefined;
      await router.push(`/admin/contests/${created.contestId}/edit`);
    }
  } catch (reason) {
    error.value = errorMessage(reason, '竞赛保存失败');
  } finally {
    saving.value = false;
  }
}

watch(draftKey, () => void load(), { immediate: true });
onBeforeUnmount(() => { disposed = true; requestSequence++; clearTimeout(pollTimer); });
</script>

<template>
  <div class="page-stack editor-page">
    <header>
      <div>
        <p class="page-kicker">管理后台 · 竞赛</p>
        <h1>{{ isEditing ? '编辑竞赛' : '新建竞赛' }}</h1>
        <p class="page-subtitle">设置赛制、时间窗口与赛题编排。</p>
      </div>
      <div class="header-actions-inline">
        <RouterLink to="/admin/contests" class="button button-secondary">返回竞赛管理</RouterLink>
      </div>
    </header>

      <div v-if="published" class="notice notice-muted">发布后本页的赛制、开始时间与赛题编排已冻结；结束时间只能延后，且一旦结束就不能再改。</div>

    <div v-if="loading" class="table-loading">正在加载竞赛数据...</div>
    <fieldset v-else class="contest-editor-fields" :disabled="saving">
      <div v-if="error" class="alert alert-error">{{ error }}</div>
    <div v-if="!metadataAvailable" class="alert alert-error">赛题信息暂不可用，请刷新后再编辑；已受理的操作会自动继续。</div>
      <div v-if="message" class="alert alert-success">{{ message }}</div>
      <div v-if="operation" :class="operation.state === 'FAILED' ? 'alert alert-error' : 'notice notice-muted'" role="status">{{ contestOperationMessage(operation) }}</div>
      <div v-if="published" class="notice notice-warning">已发布竞赛的赛制与赛题编排已冻结，仅可修改标题、描述、结束时间（只能延后）和报名窗口。</div>
      <div v-if="cancelled" class="notice notice-muted">该竞赛已取消，所有字段均不可修改。</div>
      <div v-if="hasDraft" class="notice notice-muted" role="status">
        {{ drafts.storageAvailable ? '未提交的修改已暂存在当前标签页，刷新后可继续。' : '修改暂存在内存中，刷新前请保存竞赛。' }}
        <button type="button" class="text-button" :disabled="saving" @click="drafts.write(draftKey); load()">丢弃暂存</button>
      </div>
      <section class="content-panel">
        <div class="panel-toolbar panel-toolbar-compact"><div><h2>基本信息</h2><p>标题与描述会展示在竞赛详情页。</p></div></div>
        <div class="contest-form-body">
          <label class="form-field">
            <span>竞赛标题</span>
            <input v-model="title" type="text" :disabled="cancelled || operationPending || !metadataAvailable" placeholder="例如：2026 秋季算法赛" />
          </label>
          <label class="form-field">
            <span>竞赛描述 <small>支持 Markdown</small></span>
            <textarea v-model="description" rows="8" :disabled="cancelled || operationPending || !metadataAvailable" placeholder="介绍竞赛规则、题目范围与注意事项。" />
          </label>
          <fieldset class="form-fieldset" :disabled="frozen">
            <legend>赛制</legend>
            <div class="contest-mode-options">
              <label :class="{ active: scoringMode === 'ICPC' }">
                <input v-model="scoringMode" type="radio" value="ICPC" :disabled="frozen" />
                <strong>ICPC</strong>
                <span>按过题数与罚时排名，不显示分数</span>
              </label>
              <label :class="{ active: scoringMode === 'IOI' }">
                <input v-model="scoringMode" type="radio" value="IOI" :disabled="frozen" />
                <strong>IOI</strong>
                <span>按题目得分累计计算总分</span>
              </label>
            </div>
          </fieldset>
        </div>
      </section>

      <section class="content-panel">
        <div class="panel-toolbar panel-toolbar-compact"><div><h2>时间窗口</h2><p>时间以本机时区填写，提交时自动补全秒。</p></div></div>
        <div class="contest-form-body form-grid-two">
          <label class="form-field"><span>竞赛开始时间</span><input v-model="startAt" type="datetime-local" :disabled="frozen" /></label>
          <label class="form-field"><span>竞赛结束时间</span><input v-model="endAt" type="datetime-local" :disabled="cancelled || operationPending || !metadataAvailable" /></label>
          <label class="form-field"><span>报名开始时间</span><input v-model="registrationStartAt" type="datetime-local" :disabled="cancelled || operationPending || !metadataAvailable" /></label>
          <label class="form-field"><span>报名结束时间</span><input v-model="registrationEndAt" type="datetime-local" :disabled="cancelled || operationPending || !metadataAvailable" /></label>
          <label class="form-field"><span>封榜时间 <small>预留参数，本期不生效</small></span><input v-model="freezeAt" type="datetime-local" :disabled="cancelled || operationPending || !metadataAvailable" /></label>
          <label class="checkbox-field contest-public-toggle"><input v-model="problemsPublic" type="checkbox" :disabled="cancelled || operationPending || !metadataAvailable" /><span>结束后赛题公开回题库 <small>默认关闭，仅在竞赛结束后生效。</small></span></label>
        </div>
      </section>

      <section class="content-panel">
        <div class="panel-toolbar panel-toolbar-compact">
          <div><h2>赛题编排</h2><p>按顺序展示给参赛者，可上下调整顺序。</p></div>
          <span class="panel-count">{{ rows.length }} 道题</span>
        </div>
        <div class="contest-form-body">
          <div v-if="!frozen" class="contest-problem-picker">
            <label class="select-field">
              <span>添加题目</span>
              <select v-model="selectedKey" :disabled="selectableProblems.length === 0">
                <option value="">请选择已就绪题目（须有可用标程）</option>
                <option v-for="problem in selectableProblems" :key="problem.id" :value="problem.id">{{ problem.title }}（{{ problem.id }}）</option>
              </select>
            </label>
            <button type="button" class="button button-secondary" :disabled="!selectedKey" @click="addProblem">添加题目</button>
          </div>

          <div v-if="rows.length === 0" class="empty-state">
            <strong>尚未编排赛题</strong>
            <span>请从上方选择至少一道已发布题目。</span>
          </div>
          <div v-else class="contest-problem-rows">
            <div v-for="(row, index) in rows" :key="row.problemKey" class="contest-problem-row">
              <span class="contest-problem-index">{{ String.fromCharCode(65 + index) }}</span>
              <div class="contest-problem-row-title">
                <strong>{{ problemTitle(row.problemKey) }}</strong>
                <span class="mono muted">{{ row.problemKey }}</span>
              </div>
              <label v-if="scoringMode === 'IOI'" class="compact-field">
                <span>分值</span>
                <input v-model.number="row.score" type="number" min="1" max="100000" step="1" :disabled="frozen" />
              </label>
              <div v-if="!frozen" class="row-actions">
                <button type="button" class="text-button" :disabled="index === 0" @click="moveRow(index, -1)">上移</button>
                <button type="button" class="text-button" :disabled="index === rows.length - 1" @click="moveRow(index, 1)">下移</button>
                <button type="button" class="text-button text-danger" @click="removeProblem(index)">删除</button>
              </div>
            </div>
          </div>
        </div>
      </section>

      <div class="form-actions">
        <RouterLink to="/admin/contests" class="button button-secondary">取消</RouterLink>
        <button type="button" class="button button-primary" :disabled="saving || cancelled || operationPending || !metadataAvailable" @click="save">{{ saving ? '保存中...' : '保存竞赛' }}</button>
      </div>
    </fieldset>
  </div>
</template>

<style scoped>
.contest-editor-fields { display: contents; }
</style>
