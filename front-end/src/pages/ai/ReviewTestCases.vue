<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue';
import { getProblemTestCase, listProblemTestCases } from '../../api/client';
import type { AiProblemGenerationPreview, ProblemTestCase } from '../../types';

const props = defineProps<{ problemKey: string; purposes?: AiProblemGenerationPreview['casePurposes'] }>();
const categories: Record<string, string> = {
  BOUNDARY: '边界', NORMAL: '常规', MINIMUM: '最小规模', MAXIMUM: '最大规模',
  STRUCTURE: '特殊结构', ADVERSARIAL: '易错情形', RANDOM: '随机'
};
const purpose = computed(() => props.purposes?.find(item => item.caseIndex === selected.value));
const cases = shallowRef<ProblemTestCase[]>([]);
const detail = shallowRef<ProblemTestCase>();
const selected = ref<number>();
const loading = ref(true);
const failure = ref('');
let sequence = 0;
async function select(row: ProblemTestCase) {
  const current = ++sequence;
  selected.value = row.caseIndex;
  detail.value = undefined;
  failure.value = '';
  loading.value = true;
  try {
    const data = row.fileBacked ? await getProblemTestCase(props.problemKey, row.caseIndex) : row;
    if (current === sequence) detail.value = data;
  } catch {
    if (current === sequence) failure.value = '无法加载该组数据，请重新选择。';
  } finally {
    if (current === sequence) loading.value = false;
  }
}
async function load() {
  loading.value = true;
  failure.value = '';
  try {
    cases.value = (await listProblemTestCases(props.problemKey)).filter(row => !row.sample);
    if (cases.value.length) await select(cases.value[0]);
  } catch {
    failure.value = '无法读取测试数据列表。';
  } finally {
    loading.value = false;
  }
}
onMounted(load);
const limit = 12000;
function download(text: string, suffix: string) {
  const link = document.createElement('a');
  link.href = URL.createObjectURL(new Blob([text], { type: 'text/plain;charset=utf-8' }));
  link.download = 'case-' + selected.value + suffix;
  link.click();
  setTimeout(() => URL.revokeObjectURL(link.href), 1000);
}
</script>

<template>
  <div>
    <strong>正式测试数据 · {{ cases.length }} 组</strong>
    <div class="case-list">
      <button v-for="row in cases" :key="row.caseIndex" :aria-pressed="selected === row.caseIndex"
        @click="select(row)">#{{ row.caseIndex }}</button>
    </div>
    <aside v-if="selected != null">
      <strong>测试目的 · #{{ selected }}</strong>
      <span v-if="purpose"> · {{ categories[purpose.category] || purpose.category }}</span>
      <p>{{ purpose?.rationale || '当前版本没有可匹配的测试目的。' }}</p>
    </aside>
    <p v-if="loading" role="status">正在读取数据…</p>
    <p v-else-if="failure" role="alert">{{ failure }} <button v-if="!cases.length" @click="load">重试</button></p>
    <p v-else-if="!cases.length">没有正式测试数据。</p>
    <template v-else-if="detail">
      <section v-for="part in [{ label: '输入', text: detail.inputData, bytes: detail.inputBytes },
        { label: '标准输出', text: detail.expectedOutput, bytes: detail.outputBytes }]" :key="part.label">
        <h3>{{ part.label }} <small v-if="part.bytes != null">{{ part.bytes.toLocaleString() }} B</small></h3>
        <pre>{{ part.text?.slice(0, limit) || '（空）' }}</pre>
        <small v-if="part.text?.length > limit">仅预览前 {{ limit.toLocaleString() }} 个字符。
          <button @click="download(part.text, part.label === '输入' ? '.in' : '.out')">下载完整{{ part.label }}</button>
        </small>
      </section>
    </template>
  </div>
</template>

<style scoped>
.case-list { display:flex; flex-wrap:wrap; gap:8px; margin:16px 0; }
aside { padding:14px; background:var(--primary-soft); border-radius:8px; font-size:14px; }
aside p { margin:6px 0 0; line-height:1.7; white-space:pre-wrap; }
button { padding:7px 12px; border-radius:7px; background:var(--surface-muted); color:var(--text); }
button[aria-pressed=true] { background:var(--primary); color:white; }
h3 { font-size:15px; margin:18px 0 8px; }
small { color:var(--muted); font-weight:400; }
pre { max-height:260px; overflow:auto; margin:0; padding:14px; font-size:13px; line-height:1.65; background:var(--surface-muted); border-radius:8px; }
</style>
