<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';
import { ApiError, predictCoachOutput, createCoachCommandSender, deleteCoachSession, getCoachEligibility, getCoachSession } from '../../api/client';
import type { CoachAction, CoachEligibility, CoachSession } from '../../types';

const props = defineProps<{ submissionId: string | number; learningEligible: boolean }>();
const eligibility = ref<CoachEligibility>();
const session = ref<CoachSession>();
const activeId = ref<string>();
const consent = ref(false);
const draft = ref('');
const busy = ref(false);
const error = ref('');
const confirmDelete = ref(false);
const pending = computed(() => ['QUEUED', 'RUNNING'].includes(session.value?.status ?? ''));
let timer: number | undefined;
let version = 0;
let commands = createCoachCommandSender(props.submissionId);

/** Refresh authorization before displaying any recovered or completed result. */
const refresh = async () => {
  const current = ++version;
  window.clearTimeout(timer);
  try {
    const access = await getCoachEligibility(props.submissionId);
    if (version !== current) return;
    const sessionId = access.sessionId || undefined;
    if (!access.available || sessionId !== activeId.value || access.providerDisclosure !== eligibility.value?.providerDisclosure) {
      consent.value = false;
    }
    if (sessionId !== activeId.value) confirmDelete.value = false;
    eligibility.value = access;
    activeId.value = sessionId;
    if (props.learningEligible && access.available && activeId.value) {
      const next = await getCoachSession(activeId.value);
      if (version !== current) return;
      draft.value = next.prediction ?? '';
      session.value = next;
    } else {
      draft.value = '';
      session.value = undefined;
    }
    error.value = '';
    if (pending.value) timer = window.setTimeout(refresh, 1200);
    return true;
  } catch {
    if (current !== version) return;
    session.value = undefined;
    eligibility.value = undefined;
    error.value = '暂时无法确认辅导资格，请稍后重新查询。';
  }
};

const predict = async (prediction: string) => {
  const view = session.value;
  if (!view?.candidateId || busy.value || pending.value) return;
  busy.value = true;
  const current = version;
  try {
    await predictCoachOutput(view.id, view.candidateId, prediction);
    if (current === version) await refresh();
  } catch {
    if (current === version && await refresh()) error.value = '预测保存未确认，请核对后再试。';
  } finally { busy.value = false; }
};

const act = async (action?: CoachAction) => {
  if (busy.value || !props.learningEligible || !eligibility.value?.available) return;
  const id = activeId.value;
  const disclosure = eligibility.value.providerDisclosure;
  if (action ? !id : (!consent.value || !disclosure?.trim())) return;
  const candidate = action === 'RUN' ? session.value?.candidateId : undefined;
  if (action === 'RUN' && !candidate) return;
  busy.value = true;
  error.value = '';
  const current = version;
  try {
    if (action && id) await commands.act(id, action, candidate);
    else if (disclosure) await commands.start(disclosure, eligibility.value.serverTimeMillis);
    if (current !== version) return;
    await refresh();
  } catch (cause) {
    if (current !== version) return;
    if (await refresh() && eligibility.value?.available) {
      error.value = cause instanceof ApiError ? cause.message : '操作未确认，请查看最新状态后再试。';
    }
  } finally {
    busy.value = false;
  }
};

const revoke = async () => {
  if (!activeId.value || busy.value) return;
  busy.value = true;
  const current = ++version;
  window.clearTimeout(timer);
  session.value = undefined;
  draft.value = '';
  error.value = '';
  try {
    await deleteCoachSession(activeId.value);
    if (current !== version) return;
    activeId.value = undefined;
    confirmDelete.value = false;
    consent.value = false;
    commands = createCoachCommandSender(props.submissionId);
    await refresh();
  } catch {
    if (current === version) error.value = '删除未确认，请重试。';
  } finally { busy.value = false; }
};
onMounted(refresh);
onBeforeUnmount(() => { ++version; window.clearTimeout(timer); });
</script>

<template>
  <section v-if="learningEligible || activeId" class="content-panel" aria-label="解题教练">
    <h2>解题教练</h2>
    <p v-if="error" role="alert">{{ error }} <button class="button" :disabled="busy" @click="refresh">重新查询</button></p>
    <p v-if="!learningEligible" role="status">本次提交的评测状态已变更，你仍可以撤回之前的辅导授权。</p>
    <p v-else-if="eligibility && !eligibility.available" role="status">{{ eligibility.reason || '当前提交暂不开放辅导。' }}</p>
    <template v-if="learningEligible && eligibility?.available && !activeId">
      <template v-if="eligibility.providerDisclosure?.trim()">
        <p>开始分析会将本次提交的源码和你可见的题面发送给以下模型服务。</p>
        <p>{{ eligibility.providerDisclosure }}</p>
        <p>平台保存辅导记录 7 天，你可以提前撤回授权并删除平台记录。模型服务收到的数据按其政策处理。</p>
        <label><input v-model="consent" type="checkbox" /> 同意分析本次提交</label>
        <button class="button button-primary" :disabled="!consent || busy" @click="act()">帮我定位</button>
      </template>
      <p v-else>平台尚未提供模型服务的数据处理说明，暂时无法开始辅导。</p>
    </template>
    <template v-if="session">
      <p role="status">{{ session.status === 'QUEUED' ? '已排队' : session.status === 'RUNNING' ? '正在处理' : session.status === 'FAILED' ? '本次操作未完成' : '分析完成' }}</p>
      <p v-if="session.message">{{ session.message }}</p>
      <div v-if="session.candidateInput != null"><strong>{{ session.verified ? '已验证反例' : '自测输入' }}</strong><pre>{{ session.candidateInput === '' ? '（空输入）' : session.candidateInput }}</pre></div>
      <div v-if="session.prediction != null"><strong>我的预测</strong><pre>{{ session.prediction || '已跳过' }}</pre></div>
      <div v-if="session.candidateId && !session.runRequested && !pending && session.actualOutput == null">
        <label>先手算输出
          <textarea :value="draft" maxlength="512" :disabled="busy"
            @input="draft = ($event.target as HTMLTextAreaElement).value" />
        </label>
        <button class="button" :disabled="busy || !draft.trim()" @click="predict(draft)">保存预测</button>
        <button class="button" :disabled="busy" @click="predict('')">跳过预测</button>
        <p>保存、跳过都不会执行程序。修改后请重新保存。</p>
      </div>
      <div v-if="session.actualOutput != null"><strong>本人实际输出</strong><pre>{{ session.actualOutput }}</pre></div>
      <div v-if="session.expectedOutput != null"><strong>核验后的预期输出</strong><pre>{{ session.expectedOutput }}</pre></div>
      <p v-if="session.runRequested && !pending && session.actualOutput == null">本次运行没有可展示的输出，请重新申请例子。</p>
      <label v-if="session.expectedOutput != null" :key="session.candidateId">我的修正或解释（仅留在本页）
        <textarea maxlength="512" placeholder="哪些步骤和原先的判断不同？" />
      </label>
      <div v-if="!pending" class="form-actions">
        <button class="button" :disabled="busy" @click="act('HINT')">再提示一步</button>
        <button class="button" :disabled="busy || (session.candidateId?.startsWith('dist') && !session.runRequested)" @click="act('EXAMPLE')">给我一个自测例子</button>
        <button v-if="session.candidateId && !session.runRequested && session.actualOutput == null && session.prediction != null && draft === session.prediction" class="button button-primary" :disabled="busy" @click="act('RUN')">运行这个例子</button>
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
