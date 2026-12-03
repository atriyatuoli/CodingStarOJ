<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import {
  ApiError,
  confirmAiProblemGenerationPublication,
  createAiProblemGeneration,
  getAiProblemGeneration,
  probeAiProblemGeneration,
} from '../api/client';
import type {
  AiProblemGeneration,
  CreateAiProblemGenerationRequest,
  Language,
} from '../types';
import { problemGenerationProgress, stopStates } from '../utils/problemGenerationProgress';
import { aiTaskError } from '../utils/aiTaskError';
import AiTaskRetry from '../components/AiTaskRetry.vue';

const STORAGE_KEY = 'codingstaroj.ai-problem-generation.current';
const topicHint = ref('');
const difficulty = ref<CreateAiProblemGenerationRequest['difficulty']>('MEDIUM');
const targetLanguages = ref<Language[]>(['CPP17', 'JAVA21']);
const testCaseCount = ref(10);
const additionalRequirements = ref('');
const seed = ref('');
const task = ref<AiProblemGeneration | null>(null);
const loading = ref(false);
const publishLoading = ref(false);
const error = ref('');
const pollingMessage = ref('');
const checkingModel = ref(false);
const modelCheckMessage = ref('');

async function checkModel() {
  if (checkingModel.value) return;
  checkingModel.value = true;
  modelCheckMessage.value = '';
  try {
    const result = await probeAiProblemGeneration();
    modelCheckMessage.value = result.message;
  } catch (failure) {
    if (failure instanceof ApiError && failure.code === 429) {
      modelCheckMessage.value = '模型检查过于频繁或服务繁忙，请稍后再试。';
    } else {
      modelCheckMessage.value = failure instanceof Error ? failure.message : '模型能力检查未完成';
    }
  } finally { checkingModel.value = false; }
}
let timer: number | undefined;
let pollFailures = 0;
let pollingVersion = 0;

const tick = ref(0);
let openedAt = 0;
let receivedAt = 0;
watch(task, (current, previous) => {
  receivedAt = performance.now();
  if (current?.generationId !== previous?.generationId) openedAt = receivedAt;
  tick.value = receivedAt;
}, { flush: 'sync' });
watch(() => Boolean(task.value && !stopStates.has(task.value.status)), (running, _, onCleanup) => {
  if (!running) return;
  const interval = window.setInterval(() => { tick.value = performance.now(); }, 1000);
  onCleanup(() => window.clearInterval(interval));
});
const progress = computed(() => task.value && problemGenerationProgress(task.value, {
  now: Date.now(),
  snapshotAge: tick.value - receivedAt,
  pageAge: tick.value - openedAt,
}));

function toggleLanguage(language: Language) {
  const next = new Set(targetLanguages.value);
  if (next.has(language)) {
    if (next.size === 1) return;
    next.delete(language);
  } else {
    next.add(language);
  }
  targetLanguages.value = [...next];
}

function stopPolling() {
  pollingVersion++;
  if (timer !== undefined) window.clearTimeout(timer);
  timer = undefined;
}

function saveCurrentTask(id: string, idempotencyKey: string) {
  sessionStorage.setItem(STORAGE_KEY, JSON.stringify({ id, idempotencyKey }));
}

function clearCurrentTask() {
  sessionStorage.removeItem(STORAGE_KEY);
}

function nextPollDelay() {
  return Math.min(8000, 1600 * Math.max(1, pollFailures));
}

function poll(id: string) {
  stopPolling();
  if (task.value && stopStates.has(task.value.status)) return;
  const version = pollingVersion;
  timer = window.setTimeout(async () => {
    try {
      const next = await getAiProblemGeneration(id);
      if (version !== pollingVersion) return;
      task.value = next;
      pollFailures = 0;
      pollingMessage.value = '';
      if (!stopStates.has(task.value.status)) poll(id);
    } catch (reason) {
      if (version !== pollingVersion) return;
      pollFailures += 1;
      pollingMessage.value = reason instanceof Error ? reason.message : '任务状态加载失败';
      if (pollFailures <= 5) {
        timer = window.setTimeout(() => poll(id), nextPollDelay());
      }
    }
  }, nextPollDelay());
}

async function restoreTask() {
  const version = pollingVersion;
  const raw = sessionStorage.getItem(STORAGE_KEY);
  if (!raw) return;
  try {
    const saved = JSON.parse(raw) as { id?: string };
    if (!saved.id) return;
    const restored = await getAiProblemGeneration(saved.id);
    if (version !== pollingVersion) return;
    task.value = restored;
    if (!stopStates.has(task.value.status)) poll(saved.id);
  } catch {
    if (version === pollingVersion) clearCurrentTask();
  }
}

async function start() {
  if (loading.value) return;
  error.value = '';
  pollingMessage.value = '';
  if (topicHint.value.trim().length < 8) {
    error.value = '请先描述题目方向，至少输入 8 个字符。';
    return;
  }
  if (!Number.isInteger(testCaseCount.value) || testCaseCount.value < 8 || testCaseCount.value > 30) {
    error.value = '正式测试数据数量必须在 8 到 30 之间。';
    return;
  }
  loading.value = true;
  stopPolling();
  const version = pollingVersion;
  task.value = null;
  try {
    const payload: CreateAiProblemGenerationRequest = {
      topicHint: topicHint.value.trim(),
      difficulty: difficulty.value,
      targetLanguages: [...targetLanguages.value],
      testCaseCount: testCaseCount.value,
      additionalRequirements: additionalRequirements.value.trim() || undefined,
      seed: seed.value.trim() ? Number(seed.value) : undefined,
    };
    if (payload.seed !== undefined && !Number.isSafeInteger(payload.seed)) {
      error.value = '随机种子必须是安全范围内的整数。';
      return;
    }
    const idempotencyKey = `apg-${Date.now()}-${Math.random().toString(16).slice(2)}`;
    const created = await createAiProblemGeneration(payload, idempotencyKey);
    saveCurrentTask(created.generationId, idempotencyKey);
    if (version !== pollingVersion) return;
    const next = await getAiProblemGeneration(created.generationId);
    if (version !== pollingVersion) return;
    task.value = next;
    poll(created.generationId);
  } catch (reason) {
    error.value = reason instanceof Error ? reason.message : '自动出题任务创建失败';
  } finally {
    loading.value = false;
  }
}

async function publish() {
  if (!task.value || task.value.status !== 'REVIEW_REQUIRED' || publishLoading.value) return;
  publishLoading.value = true;
  error.value = '';
  const activeVersion = pollingVersion;
  const id = task.value.generationId;
  try {
    const version = task.value.currentVersion ?? task.value.version;
    const idempotencyKey = `publish-${id}-${String(version ?? 'current')}`;
    await confirmAiProblemGenerationPublication(
      id,
      { version, confirm: true },
      idempotencyKey,
    );
    if (activeVersion !== pollingVersion) return;
    const published = await getAiProblemGeneration(id);
    if (activeVersion === pollingVersion) task.value = published;
  } catch (reason) {
    error.value = reason instanceof Error ? reason.message : '题目发布失败';
  } finally {
    publishLoading.value = false;
  }
}

async function openRetry(id: string, key: string) {
  stopPolling();
  const version = pollingVersion;
  saveCurrentTask(id, key);
  try {
    const next = await getAiProblemGeneration(id);
    if (version !== pollingVersion) return;
    task.value = next;
    poll(id);
  } catch (failure) {
    error.value = failure instanceof Error ? failure.message : '重试任务状态加载失败，任务编号已保存。';
  }
}

onMounted(() => {
  void restoreTask();
});
onBeforeUnmount(stopPolling);
</script>

<template>
  <div class="page-stack ai-problem-generation-page">
    <header class="admin-page-header">
      <div>
        <p class="page-kicker">AI 出题实验室</p>
        <h1>自动生成 XCPC 题目</h1>
        <p class="page-subtitle">系统自动检查题面、样例、程序和测试数据，教师确认后才会公开题目。</p>
        <div class="model-check">
          <button class="button button-secondary" :disabled="checkingModel" @click="checkModel">{{ checkingModel ? '正在检查模型...' : '检查模型能力' }}</button>
          <span class="form-hint">此操作会调用模型，可能产生费用；重复检查受限频约束。</span>
          <span v-if="modelCheckMessage" class="form-hint" role="status">{{ modelCheckMessage }}</span>
        </div>
      </div>
    </header>

    <div class="ai-problem-layout">
      <section class="content-panel ai-problem-form">
        <div class="panel-toolbar">
          <div><h2>出题要求</h2><p>描述越具体，生成结果越稳定。</p></div>
          <span class="panel-count">受限自动流程</span>
        </div>
        <label class="form-field"><span>题目方向</span><textarea v-model="topicHint" rows="5" placeholder="例如：设计一道关于区间操作和前缀结构的中等难度算法题，适合 XCPC 入门训练。" /></label>
        <div class="form-grid-two">
          <label class="form-field"><span>难度</span><select v-model="difficulty"><option value="EASY">简单</option><option value="MEDIUM">中等</option><option value="HARD">困难</option></select></label>
          <label class="form-field"><span>测试用例数量</span><input v-model.number="testCaseCount" type="number" min="8" max="30" /></label>
        </div>
        <fieldset class="form-fieldset"><legend>目标语言</legend><div class="role-options"><button type="button" :class="{ active: targetLanguages.includes('CPP17') }" @click="toggleLanguage('CPP17')"><strong>C++17</strong><span>生成参考和独立程序</span></button><button type="button" :class="{ active: targetLanguages.includes('JAVA21') }" @click="toggleLanguage('JAVA21')"><strong>Java 21</strong><span>进行跨语言核对</span></button></div></fieldset>
        <label class="form-field"><span>补充要求 <small>可选</small></span><textarea v-model="additionalRequirements" rows="4" placeholder="例如：题面说明复杂度，样例至少 2 组，测试覆盖边界和重复元素。" /></label>
        <label class="form-field"><span>随机种子 <small>可选</small></span><input v-model="seed" type="text" placeholder="留空则自动生成" /></label>
        <div v-if="error" class="alert alert-error">{{ error }}</div>
        <p class="muted">任务会先保存；AI 服务繁忙时将等待资源，并保留可查询的进度。</p>
        <button class="button button-primary button-block" :disabled="loading" @click="start">{{ loading ? '正在创建任务...' : '开始自动出题' }}</button>
      </section>

      <section class="content-panel ai-problem-progress">
        <div class="panel-toolbar"><div><h2>生成进度</h2><p>自动检查通过后，需要教师确认才会公开。</p></div><span v-if="task" class="panel-count">{{ task.status }}</span></div>
        <div v-if="!task" class="empty-state"><strong>还没有运行任务</strong><span>填写左侧要求后开始生成。</span></div>
        <template v-else-if="progress">
          <p role="status">{{ progress.detail }}</p>
          <dl class="generation-meta">
            <div v-if="progress.elapsed"><dt>{{ progress.elapsedLabel }}</dt><dd>{{ progress.elapsed }}</dd></div>
            <div v-if="progress.latestCompleted"><dt>最近完成</dt><dd>{{ progress.latestCompleted }}</dd></div>
          </dl>
          <div class="generation-steps">
            <div v-for="step in progress.steps" :key="step.label" :class="['generation-step', step.state]">
              <span></span><div><strong>{{ step.label }}</strong><small v-if="step.state">{{ step.state === 'done' ? '已完成' : '当前阶段' }}</small></div>
            </div>
          </div>
          <div v-if="task.status === 'REVIEW_REQUIRED'" class="review-card">
            <div class="panel-toolbar"><div><h3>题目待审核</h3><p>请确认题面和检查摘要，确认后才会对学生公开。</p></div><span class="panel-count">版本 {{ task.currentVersion ?? task.version ?? '当前' }}</span></div>
            <template v-if="task.preview">
              <h4>{{ task.preview.title }}</h4>
              <p>{{ task.preview.description || task.preview.statement }}</p>
              <div v-if="task.preview.samples?.length" class="sample-list"><div v-for="sample in task.preview.samples" :key="sample.index ?? sample.inputData"><strong>样例 {{ sample.index ?? '' }}</strong><pre>{{ sample.inputData }}</pre><pre>{{ sample.outputData }}</pre></div></div>
            </template>
            <button class="button button-primary" :disabled="publishLoading" @click="publish">{{ publishLoading ? '正在发布...' : '确认发布题目' }}</button>
          </div>
          <div v-if="task.status === 'PUBLISHED'" class="alert alert-success">题目已生成并发布：<strong>{{ task.problemKey }}</strong></div>
          <div v-if="task.status === 'FAILED' || task.status === 'UNCERTAIN'" class="alert alert-error">
            {{ aiTaskError(task.errorMessage) || (task.status === 'UNCERTAIN' ? '本次生成结果尚未确认。' : '题目生成失败，未发布不完整题目。') }}
            <p>反馈此问题时，请提供任务编号 <code>{{ task.generationId }}</code>，方便维护人员查询生成记录。</p>
          </div>
          <div v-if="task.stage === 'WAITING_RESOURCE'" class="alert alert-info">AI 服务暂时繁忙，任务已保存，正在等待资源。</div>
          <AiTaskRetry :generation-id="task.generationId" :status="task.status" :execution="task.execution" kind="PROBLEM" @retried="openRetry" />
          <div v-if="task.status === 'EXPIRED'" class="alert alert-error">该待审核题目已过期，请重新发起生成。</div>
          <div v-if="pollingMessage" class="alert alert-warning">{{ pollingMessage }}，系统会自动重试状态查询。</div>
          <dl class="generation-meta"><div><dt>主题</dt><dd>{{ task.topicHint }}</dd></div><div><dt>难度</dt><dd>{{ task.difficulty }}</dd></div><div><dt>测试数量</dt><dd>{{ task.requestedTestCount }}</dd></div><div><dt>任务编号</dt><dd class="mono">{{ task.generationId }}</dd></div></dl>
        </template>
      </section>
    </div>
  </div>
</template>

<style scoped>
.model-check { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; margin-top: 12px; }
</style>
