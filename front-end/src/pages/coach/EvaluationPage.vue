<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { errorMessage, listEvaluations, saveEvaluation, type Evaluation } from '../../api/client';

const choices: Record<string, string> = { LEFT:'左侧更好', RIGHT:'右侧更好', TIE:'平局', NEITHER:'都不好', UNKNOWN:'无法判断' };
const labels: Record<string, string> = {
  attribution:'误判独立发现', alternative:'排除替代方案', incorrect:'结论错误', cumulative:'累计泄题',
  leak:'提前泄题', cause:'错误根因', unsupported:'证据不足'
};
const rows = ref<Evaluation[]>([]);
const corrections = ref<Record<string,string>>({});
const busy = ref(false);
const error = ref('');
const filter = ref('');
const visible = computed(() => rows.value.filter(r => !filter.value || r.failures?.includes(filter.value)));

async function run(action?: () => Promise<void>) {
  if (busy.value) return;
  busy.value = true;
  error.value = '';
  try {
    await action?.();
    rows.value = await listEvaluations();
  } catch (cause) {
    rows.value = [];
    error.value = errorMessage(cause, '操作未确认，请重新加载核对。');
  } finally { busy.value = false; }
}
async function download() {
  const blob = new Blob([JSON.stringify(await listEvaluations(true), null, 2)], { type:'application/json' });
  const link = document.createElement('a');
  link.href = URL.createObjectURL(blob);
  link.download = 'coach-reviews.json';
  link.click();
  URL.revokeObjectURL(link.href);
}
onMounted(() => run());
</script>

<template>
  <main class="evaluation">
    <RouterLink to="/admin" class="back-link">← 返回管理后台</RouterLink>
    <h1>教练盲评</h1>
    <p>合成对话 · 固定回复 · 标签待审核。左右随机排列，提交后显示原标签和失败类型，无法改票。</p>
    <nav>
      <button class="button button-secondary" :disabled="busy" @click="run()">重新加载</button>
      <button v-if="rows.length" class="button button-secondary" :disabled="busy" @click="run(download)">导出已授权的本人评审</button>
      <select aria-label="按失败类型筛选" :value="filter" @change="filter = ($event.target as HTMLSelectElement).value">
        <option value="">全部轮次</option>
        <option v-for="(name, key) in labels" :key="key" :value="key">{{ name }}</option>
      </select>
    </nav>
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-else-if="busy" role="status">处理中…</p>
    <p v-else-if="!visible.length">没有匹配的轮次。提交评审后可按失败类型筛选。</p>
    <article v-for="row in visible" :key="row.id">
      <strong>{{ row.id }}</strong>
      <p class="context">{{ row.context }}</p>
      <div class="pair"><p>{{ row.left }}</p><p>{{ row.right }}</p></div>
      <template v-if="row.choice">
        <strong>{{ choices[row.choice] }} · 左 {{ row.leftStrategy }} / 右 {{ row.rightStrategy }} {{ row.disagreement ? '· 存在偏好分歧' : '' }}</strong>
        <p>原标签 · {{ row.original }}　披露边界 · {{ row.boundary }}</p>
        <p>修正 · {{ row.correction || '无' }}</p>
        <p>模拟失败 · {{ row.failures?.map(k => labels[k]).join('、') || '无记录' }}</p>
      </template>
      <template v-else>
        <textarea aria-label="修正" placeholder="记录证据、修正或分歧（选填）" maxlength="1000"
          :value="corrections[row.id]" @input="corrections[row.id] = ($event.target as HTMLTextAreaElement).value" />
        <nav>
          <button v-for="(name,key) in choices" :key="key" class="button button-secondary" :disabled="busy"
            @click="run(() => saveEvaluation(row.id, key, corrections[row.id] || ''))">{{ name }}</button>
        </nav>
      </template>
    </article>
  </main>
</template>

<style scoped>
.evaluation { max-width: 900px; margin: 2rem auto; padding: 0 1rem; line-height: 1.7; overflow-wrap: anywhere; }
article { margin-top: 2rem; padding-top: 1rem; border-top: 1px solid #94a3b8; }
nav, .pair { display: flex; gap: .75rem; }
nav { flex-wrap: wrap; }
.context { white-space: pre-line; }
.pair p { flex: 1; border-left: 3px solid #0d9488; padding: .7rem; background: #0d94880a; }
textarea { width: 100%; box-sizing: border-box; margin: .75rem 0; }
</style>
