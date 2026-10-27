<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue';
import { createEvaluationChangeSender, createProblemTestCase, deleteProblemTestCase, listProblemTestCases, updateProblemTestCase } from '../api/client';
import { useProblemEvaluationChange } from '../composables/useProblemEvaluationChange';
import ProblemEvaluationProgress from './ProblemEvaluationProgress.vue';
import type { ProblemTestCase, SaveProblemTestCaseRequest } from '../types';

const props = defineProps<{ problemId: string; archived: boolean }>();
const cases = ref<ProblemTestCase[]>([]);
const loading = ref(true);
const saving = ref(false);
const deletingIndex = ref<number | null>(null);
const editingIndex = ref<number | null>(null);
const error = ref('');
const message = ref('');
const form = reactive<SaveProblemTestCaseRequest>({ inputData: '' });
const sendChange = createEvaluationChangeSender();
const { operation, unavailable, blocked, resuming, accept, refresh, resume } = useProblemEvaluationChange(() => props.problemId, load);

async function load() {
  loading.value = true;
  error.value = '';
  try { cases.value = await listProblemTestCases(props.problemId); }
  catch (reason) { error.value = reason instanceof Error ? reason.message : '测试数据加载失败'; }
  finally { loading.value = false; }
}
function clearForm() { editingIndex.value = null; form.inputData = ''; }
function beginEdit(testCase: ProblemTestCase) {
  if (testCase.sample || props.archived || blocked.value) return;
  editingIndex.value = testCase.caseIndex;
  form.inputData = testCase.inputData;
  error.value = '';
  message.value = '';
}
function cancelEdit() { clearForm(); error.value = ''; }

async function save() {
  if (saving.value || props.archived || blocked.value) return;
  saving.value = true;
  error.value = '';
  message.value = '';
  try {
    const index = editingIndex.value;
    const inputData = form.inputData;
    const saved = await sendChange(JSON.stringify([props.problemId, index, inputData]), (operationId) => index === null
      ? createProblemTestCase(props.problemId, { inputData, operationId })
      : updateProblemTestCase(props.problemId, index, { inputData, operationId }));
    accept(saved.operation);
    message.value = saved.operation?.effective ? '测试数据已生效，期望输出由标程生成。' : '修改已受理，正在协调重测。';
    clearForm();
    await load();
  } catch (reason) {
    error.value = reason instanceof Error ? reason.message : '测试数据保存失败';
    void refresh();
  } finally { saving.value = false; }
}

async function remove(testCase: ProblemTestCase) {
  if (deletingIndex.value !== null || props.archived || testCase.sample || blocked.value) return;
  if (!window.confirm(`确定删除测试点 #${testCase.caseIndex}？删除后编号不会重新排序。`)) return;
  deletingIndex.value = testCase.caseIndex;
  error.value = '';
  message.value = '';
  try {
    const result = await sendChange(JSON.stringify([props.problemId, 'delete', testCase.caseIndex]),
      (key) => deleteProblemTestCase(props.problemId, testCase.caseIndex, key));
    accept(result);
    if (editingIndex.value === testCase.caseIndex) clearForm();
    message.value = result.effective ? `测试点 #${testCase.caseIndex} 已删除。` : '删除请求已受理，当前测试集仍保留该测试点。';
    await load();
  } catch (reason) { error.value = reason instanceof Error ? reason.message : '测试数据删除失败'; void refresh(); }
  finally { deletingIndex.value = null; }
}
function formatDate(value: string) { return value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '-'; }
onMounted(() => void load());
</script>

<template>
  <div class="test-case-workspace">
    <div class="workspace-subhead"><div><h3>测试数据管理</h3><p>只需填写输入，服务端会运行所有已启用标程并自动保存一致的期望输出。</p></div><span class="workflow-step">步骤 3 / 3</span></div>
    <div v-if="error" class="alert alert-error">{{ error }}</div>
    <div v-if="message" class="alert alert-success">{{ message }}</div>
    <ProblemEvaluationProgress :operation="operation" :unavailable="unavailable" :resuming="resuming" @resume="resume" @refresh="refresh" />
    <div v-if="archived" class="notice notice-muted">该题目已归档，测试数据只读。</div>
    <div v-if="loading" class="loading-state">正在加载测试数据...</div>
    <template v-else>
      <section v-if="cases.length" class="test-case-list" aria-label="测试数据列表">
        <article v-for="testCase in cases" :key="testCase.caseIndex" class="test-case-card">
          <div class="test-case-card-heading"><div><span class="test-case-index">#{{ testCase.caseIndex }}</span><span :class="['sample-tag', { 'hidden-tag': !testCase.sample }]">{{ testCase.sample ? '样例' : '正式' }}</span></div><div v-if="!testCase.sample && !archived" class="test-case-actions"><button type="button" class="text-button" :disabled="blocked" @click="beginEdit(testCase)">编辑</button><button type="button" class="text-button text-danger" :disabled="blocked || deletingIndex === testCase.caseIndex" @click="remove(testCase)">{{ deletingIndex === testCase.caseIndex ? '删除中...' : '删除' }}</button></div></div>
          <div class="test-case-meta">{{ testCase.sample ? '题面样例' : '正式评测数据' }} · {{ formatDate(testCase.createdAt) }}</div>
          <div class="test-case-output-grid"><label><span>输入</span><textarea :value="testCase.inputData || '（空输入）'" readonly spellcheck="false" /></label><label><span>期望输出 <small>服务端生成</small></span><textarea :value="testCase.expectedOutput || '（空输出）'" readonly spellcheck="false" /></label></div>
        </article>
      </section>
      <div v-else class="empty-state"><strong>还没有正式测试数据</strong><span>添加输入后，系统会自动生成期望输出。</span></div>

      <section v-if="!archived" class="test-case-form content-panel"><div class="section-heading"><h3>{{ editingIndex === null ? '添加正式测试数据' : `编辑测试点 #${editingIndex}` }}</h3><p>无输入的测试点可以保持为空。</p></div><label class="form-field"><span>测试输入</span><textarea v-model="form.inputData" rows="8" spellcheck="false" placeholder="请输入测试数据；无输入题目可直接留空" /></label><p class="form-hint">保存时会运行标程生成答案。重复输入、超限输入或标程不一致时不会保存。</p><div class="form-actions"><button v-if="editingIndex !== null" type="button" class="button button-secondary" @click="cancelEdit">取消编辑</button><button type="button" class="button button-primary" :disabled="saving || blocked" @click="save">{{ saving ? '运行标程中...' : editingIndex === null ? '生成答案并添加' : '重新生成并保存' }}</button></div></section>
    </template>
  </div>
</template>
