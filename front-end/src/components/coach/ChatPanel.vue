<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue';
import { createIdempotentSender, coachChat, type ChatPreview, type ChatSummary, type ChatTurn } from '../../api/client';

const props = defineProps<{ topic: string }>();
const sessions = ref<ChatSummary[]>([]);
const active = ref<ChatSummary>();
const key = ref(props.topic);
const preview = ref<ChatPreview>();
const turns = ref<ChatTurn[]>([]);
const question = ref('');
const submission = ref('');
const code = ref('');
const snippet = ref('');
const statement = ref(false);
const consent = ref(false);
const busy = ref(false);
const error = ref('');
const last = computed(() => turns.value[turns.value.length - 1]);
const pending = computed(() => ['RUNNING', 'QUEUED'].includes(last.value?.status || ''));
let version = 0;
let timer: ReturnType<typeof setTimeout>;
let stream: EventSource | undefined;

function stop() {
  clearTimeout(timer);
  stream?.close();
  stream = undefined;
}
function reset() {
  version++;
  stop();
  active.value = preview.value = undefined;
  turns.value = [];
  error.value = question.value = submission.value = code.value = snippet.value = '';
  consent.value = statement.value = busy.value = false;
}
onUnmounted(reset);

async function run(action: (v: number) => Promise<void>) {
  const v = version;
  busy.value = true;
  error.value = '';
  try { await action(v); }
  catch (e) { if (version === v) error.value = e instanceof Error ? e.message : '连接失败，请重新读取会话'; }
  finally { if (version === v) busy.value = false; }
}

async function refresh(v: number, id: string) {
  stop();
  try {
    const result = await coachChat.read(id);
    if (version !== v) return;
    turns.value = result;
    if (!pending.value) return;
    const again = () => { if (v === version) void run(() => refresh(v, id)); };
    timer = setTimeout(again, 3500);
    if (typeof EventSource !== 'undefined') {
      stream = coachChat.progress(id);
      const source = stream;
      source.onmessage = event => {
        if (stream === source && event.data !== last.value?.status) again();
      };
      source.onerror = () => source.close();
    }
  } catch (e) {
    if (version === v) turns.value = [];
    throw e;
  }
}

function open(item?: ChatSummary) {
  reset();
  active.value = item;
  if (item) key.value = item.problemKey;
  return run(async v => {
    const data = await coachChat.preview(key.value);
    if (v !== version) return;
    preview.value = data;
    if (item) await refresh(v, item.id);
  });
}

onMounted(() => run(async v => {
  const list = await coachChat.list();
  if (v !== version) return;
  sessions.value = list;
  const item = props.topic ? list.find(s => s.problemKey === props.topic) : list[0];
  if (item || key.value) await open(item);
}));

function reference() {
  const id = submission.value;
  return run(async v => {
    const data = await coachChat.preview(key.value, id);
    if (version === v && submission.value === id) code.value = data.sourceCode || '';
  });
}

const createSession = createIdempotentSender();
const sendQuestion = createIdempotentSender();

function ask() {
  if (!preview.value || pending.value || busy.value || (!active.value && !consent.value)) return;
  const policy = preview.value.providerDisclosure;
  return run(async v => {
    const item = active.value || await createSession(JSON.stringify([key.value, policy]),
      id => coachChat.create(key.value, policy, id));
    if (v !== version) return;
    if (!active.value) sessions.value.unshift(item);
    active.value = item;
    const body = { question: question.value,
      statement: statement.value, submissionId: code.value ? Number(submission.value) : null, snippet: snippet.value || null };
    await sendQuestion(JSON.stringify([item.id, body]), requestId => coachChat.ask(item.id, { requestId, ...body }));
    if (v !== version) return;
    question.value = submission.value = snippet.value = code.value = '';
    statement.value = false;
    await refresh(v, item.id);
  });
}

function remove(item: ChatSummary) {
  if (!confirm('撤回授权并永久删除这段对话？')) return;
  if (active.value?.id === item.id) reset();
  return run(async () => {
    await coachChat.delete(item.id);
    sessions.value = sessions.value.filter(s => s.id !== item.id);
  });
}
</script>

<template>
  <section class="coach-layout">
    <aside class="content-panel">
      <h2>解题教练</h2>
      <form class="row" @submit.prevent="open()">
        <input v-model.trim="key" required maxlength="64" placeholder="输入题号" aria-label="题号" @input="reset" />
        <button class="button button-primary">新对话</button>
      </form>
      <h3>最近七天</h3>
      <div v-for="item in sessions" :key="item.id" class="row">
        <button class="history" :aria-current="active?.id === item.id" @click="open(item)">{{ item.problemKey }} · {{ new Date(item.expiresAt - 604800000).toLocaleDateString() }}</button>
        <button class="link" @click="remove(item)">删除</button>
      </div>
    </aside>
    <div class="content-panel">
      <h2>{{ key || '选择一道练习题' }}</h2>
      <p v-if="!preview && !error">输入题号或从题目页进入，无需先提交代码。</p>
      <div v-if="error" role="alert" class="alert alert-error">{{ error }}
        <button v-if="active" class="link" @click="open(active)">重新读取</button>
      </div>
      <article v-for="t in turns" :key="t.seq">
        <strong>我的问题</strong>
        <slot name="markdown" :text="t.ask.question">{{ t.ask.question }}</slot>
        <small>{{ t.ask.statement ? '题面 ' : '' }}{{ t.ask.submissionId ? '提交 #' + t.ask.submissionId : '' }}</small>
        <details v-if="t.ask.snippet"><summary>代码片段</summary><pre>{{ t.ask.snippet }}</pre></details>
        <template v-if="t.status === 'DONE'">
          <strong>教练</strong> <small>{{ t.mode }} · {{ t.idea }} · {{ t.goal }}</small>
          <slot name="markdown" :text="t.message">{{ t.message }}</slot>
        </template>
        <p v-else aria-live="polite">{{ t.status === 'FAILED' ? '未能取得回复。可重新提问。' : t.status === 'RUNNING' ? '正在组织提示…' : '已排队…' }}</p>
      </article>
      <form v-if="preview" @submit.prevent="ask">
        <fieldset :disabled="busy || pending">
          <label for="question">说说你的思路，或直接提问</label>
          <textarea id="question" v-model.trim="question" required maxlength="2000" rows="4" placeholder="我只想到枚举，怎么估算会不会超时？" />
          <div class="row">
            <label><input v-model="statement" type="checkbox" /> 引用题面</label>
            <details><summary>预览题面</summary><pre>{{ preview.statement }}</pre></details>
          </div>
          <div class="row">
            <input v-model.trim="submission" inputmode="numeric" placeholder="本人练习提交编号" aria-label="提交编号" @input="code = ''" />
            <button type="button" class="link" :disabled="!submission" @click="reference">预览并引用</button>
            <button v-if="code" type="button" class="link" @click="code = submission = ''">移除</button>
          </div>
          <pre v-if="code">{{ code }}</pre>
          <details><summary>代码片段{{ snippet ? '（已引用）' : '' }}</summary>
            <textarea v-model="snippet" rows="5" maxlength="4000" placeholder="粘贴代码，不会运行" />
            <button type="button" class="link" @click="snippet = ''">移除片段</button>
          </details>
          <small>对话保留七天，可随时撤回并删除。{{ preview.providerDisclosure }}</small>
          <label v-if="!active"><input v-model="consent" type="checkbox" required /> 同意将对话及所选引用交给教练处理</label>
          <button class="button button-primary" :disabled="!question || (!active && !consent) || (!!submission && !code)">发送问题</button>
        </fieldset>
      </form>
    </div>
  </section>
</template>

<style scoped>
.coach-layout { display:grid; grid-template-columns:16rem minmax(0,1fr); gap:1rem; align-items:start; }
.content-panel { min-width:0; padding:1.25rem; overflow-wrap:anywhere; }
h2 { margin-top:0; }
.row { display:flex; align-items:center; flex-wrap:wrap; gap:.6rem; }
fieldset { display:grid; min-width:0; gap:.85rem; margin:1rem 0 0; padding:0; border:0; }
textarea, input:not([type=checkbox]) { min-width:0; width:100%; flex:1; padding:.65rem; border:1px solid #cbd5e1; border-radius:5px; font:inherit; box-sizing:border-box; }
.history,.link,summary { border:0; background:none; color:#245aa8; cursor:pointer; padding:.5rem 0; }
.history { flex:1; text-align:left; }
.history[aria-current=true] { font-weight:bold; text-decoration:underline; }
article { border-bottom:1px solid #dce3eb; padding:1rem 0; }
strong { display:inline-block; margin:.4rem 0; }
small { color:#52657d; }
pre,details,:deep(.statement-renderer) { max-width:100%; overflow:auto; }
fieldset>.button { justify-self:start; }
@media(max-width:720px) { .coach-layout { grid-template-columns:minmax(0,1fr); } aside { max-height:12rem; overflow:auto; } }
</style>
