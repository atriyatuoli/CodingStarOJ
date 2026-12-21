<script setup lang="ts">
import { computed, ref, watch } from 'vue';

const props = defineProps<{
  practice: 'distance' | 'queue';
  problemKey: string;
  userId: number;
  result?: { stdin: string; stdout: string };
}>();
const emit = defineEmits<{ load: [sample: { inputData: string; outputData: string }] }>();
const queue = props.practice === 'queue';
const examples = queue ? [[8,3,0,6], [0], [1,0,0], [5], [0,4,5,0]] : [[1,2,1,1,2,1], [1,1], [1,2,2,1], [1,3,2,1,2,1], [2,2,1,3,1], [3,1,4,1]];
function brute(values: number[]) {
  if (queue) {
    const line: number[] = [];
    for (const event of values) event ? line.push(event) : line.shift();
    return String(line[0] ?? -1);
  }
  const minimum = Math.min(...values);
  let best = values.length;
  for (let i = 0; i < values.length; i++) {
    for (let j = i + 1; j < values.length; j++) {
      if (values[i] === minimum && values[j] === minimum) best = Math.min(best, j - i);
    }
  }
  return String(best);
}
const cases = examples.map(values => ({ inputData: values.length + '\n' + values.join(' '), outputData: brute(values) }));
const index = ref(0);
const steps = queue ? ['手算', '建模', '编码'] : ['手算', '建模', '编码', '观察', '猜想', '证明与优化'];
const prompts: Record<string, string> = queue ? {
  手算: '队列起初为空，按顺序记录每次操作后的队首。最后还剩谁？',
  建模: '什么情况下队首会变化？空队遇到 0 怎么办？',
  编码: '如何按输入顺序处理事件？如何区分空队和有队首？',
  练习结束: '本轮模拟已结束。检查每次操作的开销能否满足规模要求。'
} : {
  建模: '如何用 i、j 写出下标约束、数值条件和最小化目标？',
  编码: '把下标约束翻译成循环范围。固定 i，j 从哪里开始？何时更新答案？',
  观察: '最小值出现在位置 0、3、5。按 (0,3)、(0,5)、(3,5) 记录三个距离。',
  猜想: '哪些比较可以省？写出你的猜想，或构造反例检查它。',
  证明与优化: '为什么你的方法不会漏掉更小的距离？你会维护什么信息，时间和空间开销是多少？'
};
const hints: Record<string, string> = queue ? {
  手算: '画一排方格，正数加在末尾，0 划掉最左边仍在排队的人。',
  建模: '对空队列连续做两次出队，状态如何？',
  编码: '可以只移动队首下标，不搬动后面的人。'
} : {
  手算: '先圈出全局最小值，再看它出现的位置。',
  建模: '约定 i 在 j 左边。下标从 0 开始，最后一个下标是多少？',
  编码: '对照 0 ≤ i < j < n。两端都等于全局最小值时，用 j − i 和当前答案比较。',
  观察: '先比较从位置 0 出发的两个距离。',
  猜想: '试着移动中间的位置，你的结论还成立吗？',
  证明与优化: '试用三个递增下标写不等式，或用你自己的方法证明。'
};
const key = ['oj.practice.v1', props.userId, props.problemKey, props.practice].join('.');
const saved = ref(true);
const blank = () => ({ step: '手算', runs: [] as string[], notes: {} as Record<string, string>, hints: [] as string[], paused: false });
const book = ref(blank());
try {
  const value = JSON.parse(localStorage.getItem(key) || 'null');
  if (value && typeof value.notes === 'object' && value.notes && Array.isArray(value.hints) && Array.isArray(value.runs)
      && [...steps, '辨析', '找最小值', '练习结束'].includes(value.step)) book.value = { ...blank(), ...value };
} catch { saved.value = false; }
watch(book, value => {
  try { localStorage.setItem(key, JSON.stringify(value)); saved.value = true; }
  catch { saved.value = false; }
}, { deep: true, flush: 'sync' });
const step = computed({ get: () => book.value.step, set: value => { book.value.step = value; } });
const feedback = ref('');
function checkDistances() {
  const distances = (book.value.notes.观察 ?? '').trim().split(/[，,、\s]+/).map(Number);
  if (distances.length !== 3) {
    feedback.value = '依次写出三个距离，用空格或逗号分隔。';
    return;
  }
  const pairs = [[0, 3], [0, 5], [3, 5]];
  const wrong = pairs.find(([i, j], k) => distances[k] !== j - i);
  feedback.value = wrong ? '再算一下 ' + wrong.join(' 到 ') + ' 的距离。' : '';
  if (!wrong) step.value = '猜想';
}
watch(() => props.result, result => {
  if (!result || book.value.paused) return;
  const sample = cases.find(item => item.inputData === result.stdin.trim());
  if (!sample) return;
  const actual = result.stdout.trimEnd();
  const match = actual === sample.outputData;
  const line = sample.inputData.split('\n').slice(1).join(' ') + (queue ? ' · 模拟结果 ' : ' · 暴力结果 ') + sample.outputData
    + ' · 实际输出 ' + (actual.slice(0, 80) || '（空）') + (match ? ' · 仅此例一致' : ' · 有差异，请逐步手算');
  book.value.runs = [line, ...book.value.runs.slice(0, 9)];
  if (!queue && match && step.value === '编码' && !book.value.notes.证明与优化) step.value = '观察';
});
</script>

<template>
  <section class="practice">
    <h2>推导练习 · {{ step }}</h2>
    <button v-if="book.paused" @click="book.paused = false">继续练习</button>
    <template v-else>
      <nav aria-label="选择练习环节">
        <button v-for="stage in steps" :key="stage" :aria-pressed="step === stage" @click="step = stage">{{ stage }}</button>
      </nav>
      <template v-if="!queue && step === '手算'">
        <p>手算 [{{ examples[index].join(',') }}]，你会选择什么样的两个位置？</p>
        <button @click="step = '辨析'">任意相等的数</button>
        <button @click="step = '建模'">两个全局最小值</button>
      </template>
      <template v-else-if="step === '辨析'">
        <p>[1,2,2,1] 中选两个 2 合法吗？为什么？</p>
        <button @click="step = '建模'">不合法</button>
        <button @click="step = '找最小值'">合法</button>
      </template>
      <template v-else-if="step === '找最小值'">
        <p>把 2 和第一个数比较。哪个才是全局最小值？</p>
        <button @click="step = '辨析'">再想想</button>
      </template>
      <p v-else>{{ prompts[step] }}</p>
      <textarea :aria-label="step + '记录'" placeholder="写下手算、理由或伪代码…" rows="2" maxlength="2000"
        :value="book.notes[step] || ''" @input="book.notes[step] = ($event.target as HTMLTextAreaElement).value" />
      <div v-if="step === '观察'">
        <button @click="checkDistances">核对距离</button>
        <span role="status">{{ feedback }}</span>
      </div>
      <div>
        <button v-if="step === '猜想' && book.notes.猜想?.trim()" @click="step = '证明与优化'">验证猜想</button>
        <button v-if="step === '证明与优化'" @click="step = '编码'">编码并对拍</button>
        <button v-if="['手算','建模'].includes(step)" @click="step = '编码'">直接编码</button>
        <button v-if="hints[step] && !book.hints.includes(step)" @click="book.hints.push(step)">提示</button>
        <button @click="book.paused = true">暂停</button>
      </div>
      <p v-for="name in book.hints" :key="name">已看提示 · {{ name }}　{{ hints[name] }}</p>
      <p>先预测输出，再载入并点击「运行自测」。仅检查当前例子。<br />{{ cases[index].inputData.replace('\n', ' → ') }}</p>
      <button @click="index = (index + 1) % cases.length">换例子</button>
      <button @click="emit('load', cases[index])">载入自测</button>
      <p role="status">{{ book.runs[0] }}</p>
      <div v-if="queue && step === '编码' && book.runs.length">
        还可以换例子，检查空队列和连续出队。
        <button @click="step = '练习结束'">结束模拟</button>
      </div>
      <details>
        <summary>此前对拍记录</summary>
        <p v-for="(line, i) in book.runs.slice(1)" :key="i">{{ line }}</p>
      </details>
      <details>
        <summary>我的思路 · 点击对应环节可修正</summary>
        <p v-for="(text, name) in book.notes" :key="name">{{ name }}　{{ text }}</p>
      </details>
    </template>
    <small>{{ saved ? '笔记仅保存在本机' : '本机保存不可用，请复制笔记' }}</small>
  </section>
</template>

<style scoped>
.practice {
  margin: 18px 0;
  padding: 16px;
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--surface-soft);
  overflow-wrap: anywhere;
}
h2 { margin: 0 0 10px; font-size: 1rem; }
button {
  padding: 5px 9px;
  margin: 2px 6px 2px 0;
  color: var(--text-strong);
  border: 1px solid var(--line);
  border-radius: 6px;
  background: var(--surface);
  cursor: pointer;
}
button:hover, button[aria-pressed="true"] { color: white; background: #2259ba; }
textarea { width: 100%; margin: 10px 0; resize: vertical; }
summary { cursor: pointer; }
p, details { margin: 9px 0; white-space: pre-wrap; }
small { color: var(--text-muted); }
</style>
