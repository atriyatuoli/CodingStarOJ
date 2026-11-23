<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';
import { deleteCoachSession, getCoachEligibility, getCoachSession, sendCoachAction, startCoachSession } from '../api/client';
import type { CoachAction, CoachEligibility, CoachSession } from '../types';

const props = defineProps<{ submissionId: string | number }>();
const eligibility = ref<CoachEligibility>();
const session = ref<CoachSession>();
const activeId = ref<string>();
const consent = ref(false);
const busy = ref(false);
const error = ref('');
const confirmDelete = ref(false);
const pending = computed(() => ['QUEUED', 'RUNNING'].includes(session.value?.status ?? ''));
let timer: number | undefined;
let version = 0;
let retryKey: { intent: string; id: string } | undefined;

/** Refresh authorization before displaying any recovered or completed result. */
const refresh = async () => {
  const current = ++version;
  window.clearTimeout(timer);
  try {
    const access = await getCoachEligibility(props.submissionId);
    if (version !== current) return;
    eligibility.value = access;
    activeId.value = access.sessionId || undefined;
    if (access.available && activeId.value) {
      const next = await getCoachSession(activeId.value);
      if (version !== current) return;
      session.value = next;
    } else {
      session.value = undefined;
    }
    error.value = '';
    if (pending.value) timer = window.setTimeout(refresh, 1200);
  } catch {
    if (current !== version) return;
    session.value = undefined;
    eligibility.value = undefined;
    error.value = '暂时无法确认辅导资格，请稍后重新查询。';
  }
};

const act = async (action?: CoachAction) => {
  if (busy.value || !eligibility.value?.available) return;
  const id = activeId.value;
  if (action ? !id : !consent.value) return;
  const candidate = action === 'RUN' ? session.value?.candidateId : undefined;
  if (action === 'RUN' && !candidate) return;
  const intent = JSON.stringify([id, action, candidate]);
  if (retryKey?.intent !== intent) retryKey = { intent, id: crypto.randomUUID() };
  busy.value = true;
  const current = version;
  try {
    if (action && id) await sendCoachAction(id, action, retryKey.id, candidate);
    else await startCoachSession(props.submissionId, retryKey.id);
    if (current !== version) return;
    retryKey = undefined;
    await refresh();
  } catch {
    if (current !== version) return;
    await refresh();
    error.value = '操作未确认，请查看最新状态后再试。';
  } finally {
    busy.value = false;
  }
};

const revoke = async () => {
  if (!activeId.value || busy.value) return;
  busy.value = true;
  ++version;
  window.clearTimeout(timer);
  try {
    await deleteCoachSession(activeId.value);
    activeId.value = undefined;
    session.value = undefined;
    confirmDelete.value = false;
    consent.value = false;
    await refresh();
  } catch {
    error.value = '删除未确认，请重试。';
  } finally { busy.value = false; }
};
onMounted(refresh);
onBeforeUnmount(() => { ++version; window.clearTimeout(timer); });
</script>

<template>
  <section class="content-panel" aria-label="解题教练">
    <h2>解题教练</h2>
    <p v-if="error" role="alert">{{ error }} <button class="button" :disabled="busy" @click="refresh">重新查询</button></p>
    <p v-if="eligibility && !eligibility.available">当前提交暂不开放辅导。</p>
    <template v-if="eligibility?.available && !activeId">
      <p>教练会将本次提交的源码和公开题面发送给平台配置的模型。辅导记录保存 7 天，你可以提前撤回授权并删除记录。</p>
      <label><input v-model="consent" type="checkbox" /> 同意分析本次提交</label>
      <button class="button button-primary" :disabled="!consent || busy" @click="act()">帮我定位</button>
    </template>
    <template v-if="session">
      <p role="status">{{ session.status === 'QUEUED' ? '已排队' : session.status === 'RUNNING' ? '正在处理' : session.status === 'FAILED' ? '本次操作未完成' : '分析完成' }}</p>
      <p v-if="session.message">{{ session.message }}</p>
      <div v-if="session.candidateInput != null"><strong>{{ session.verified ? '已验证反例' : '自测输入' }}</strong><pre>{{ session.candidateInput }}</pre></div>
      <div v-if="session.actualOutput != null"><strong>本人实际输出</strong><pre>{{ session.actualOutput }}</pre></div>
      <div v-if="session.expectedOutput != null"><strong>核验后的预期输出</strong><pre>{{ session.expectedOutput }}</pre></div>
      <div v-if="session.status === 'READY'" class="form-actions">
        <button class="button" :disabled="busy" @click="act('HINT')">再提示一步</button>
        <button class="button" :disabled="busy" @click="act('EXAMPLE')">给我一个自测例子</button>
        <button v-if="session.candidateId && session.actualOutput == null" class="button button-primary" :disabled="busy" @click="act('RUN')">运行这个例子</button>
        <button v-if="session.verified" class="button" :disabled="busy" @click="act('EXPLAIN')">解释这次差异</button>
      </div>
    </template>
    <div v-if="activeId">
      <button v-if="!confirmDelete" class="button" :disabled="busy" @click="confirmDelete = true">撤回授权并删除记录</button>
      <template v-else><p>确认删除本次辅导记录？原提交会保留。</p>
        <button class="button" :disabled="busy" @click="revoke">确认删除</button>
        <button class="button" :disabled="busy" @click="confirmDelete = false">取消</button>
      </template>
    </div>
  </section>
</template>
