<script setup lang="ts">
import { computed, ref, toRef } from 'vue';
import CodeEditor from '../../components/shared/CodeEditor.vue';
import ProblemWorkspaceLayout from '../../components/problem/ProblemWorkspaceLayout.vue';
import { approveProblemDraft, confirmAiProblemGenerationPublication } from '../../api/client';
import type { AiProblemGeneration } from '../../types';
import StatementRenderer from '../../statement/StatementRenderer.vue';
import GenerationStatement from './GenerationStatement.vue';
import ReviewTestCases from './ReviewTestCases.vue';

const props = defineProps<{ task: AiProblemGeneration; inspecting: boolean }>();
const emit = defineEmits<{ refresh: [] }>();
const task = toRef(props, 'task');
const preview = computed(() => draft.value && !props.inspecting ? undefined : task.value.preview);
const draft = computed(() => task.value?.status === 'DRAFT_REVIEW');
const final = computed(() => task.value?.status === 'REVIEW_REQUIRED');
const tab = ref('STD 标程');
const error = ref('');
const submitting = ref(false);
const complexity = computed(() => {
  const c = preview.value?.complexity;
  return typeof c === 'string' ? c : [c?.time, c?.space].filter(Boolean).join(' · ');
});
async function submit() {
  const t = task.value;
  const version = t?.currentVersion ?? t?.version;
  if (!t || !version || submitting.value || !preview.value) return;
  submitting.value = true;
  error.value = '';
  try {
    if (draft.value && typeof t.version === 'string' && preview.value.references?.length) {
      await approveProblemDraft(t.generationId, t.version);
    } else if (final.value) {
      await confirmAiProblemGenerationPublication(t.generationId, { version, confirm: true },
        `publish-${t.generationId}-${version}`);
    } else return;
    emit('refresh');
  } catch (e) {
    error.value = e instanceof Error ? e.message : '结果未确认，请刷新任务状态。';
  } finally {
    submitting.value = false;
  }
}
</script>

<template>
  <section class="page-stack review-page">
    <div v-if="error" role="alert" class="alert alert-error">{{ error }}
      <button class="button button-secondary" :disabled="submitting" @click="emit('refresh')">刷新状态</button>
    </div>
    <template v-if="preview">
      <header v-if="draft || final" class="review-head">
        <div>
          <p class="page-kicker">{{ draft ? '题面初审' : '发布前终审' }} · #{{ task.generationId.slice(-8) }}</p>
          <p class="page-subtitle">{{ draft ? '仅有公开样例。初审通过后将调用模型生成正式数据，可能产生费用。' : '请核对题面、标程与测试数据。确认发布后学生即可查看题目。' }}</p>
        </div>
        <button class="button button-primary" :disabled="submitting || !!error || !(task.currentVersion ?? task.version) || (draft && !preview.references?.length)" @click="submit">
          {{ submitting ? '正在提交…' : draft ? '初审通过，生成 ' + task.requestedTestCount + ' 组测试数据' : '确认发布题目' }}
        </button>
      </header>
      <header v-else class="review-head">
        <p class="page-kicker">
          {{ preview.approvedDraft ? '初审通过版本' : task.status === 'PUBLISHED' ? '发布时版本' : '留存候选版本' }} · 只读
        </p>
      </header>
    </template>
      <ProblemWorkspaceLayout>
        <template #statement>
        <article class="statement-card reader" aria-label="题面和公开样例">
          <header class="statement-header">
            <div>
              <p class="page-kicker">题目 {{ task.problemKey || '#' + task.generationId.slice(-8) }}</p>
              <h1>{{ preview?.title || task.topicHint }}</h1>
              <span v-if="task.difficulty" :class="['difficulty-badge', 'difficulty-' + task.difficulty.toLowerCase()]">{{ ({ EASY: '简单', MEDIUM: '中等', HARD: '困难' })[task.difficulty] }}</span>
            </div>
            <div class="problem-limits">
              <span v-if="preview?.timeLimitMs"><strong>{{ preview.timeLimitMs }}</strong> ms</span>
              <span v-if="preview?.memoryLimitMb"><strong>{{ preview.memoryLimitMb }}</strong> MB</span>
            </div>
          </header>
          <div class="statement-body statement-rich-body">
          <GenerationStatement v-if="preview" :preview="preview" />
          <section v-else class="statement-section empty-statement"><h2>题目描述</h2></section>
          <section class="statement-section public-samples-section">
            <h2>公开样例</h2>
            <div class="sample-stack">
              <article v-if="!preview" class="sample-card empty-sample">
                <div class="sample-grid">
                  <div><div class="code-label">输入</div><pre></pre></div>
                  <div><div class="code-label">输出</div><pre></pre></div>
                </div>
              </article>
              <article v-for="sample in preview?.samples" :key="sample.index" class="sample-card">
                <div class="sample-card-title">样例 {{ sample.index }}</div>
                <div class="sample-grid">
                  <div><div class="code-label">输入</div><pre>{{ sample.inputData }}</pre></div>
                  <div><div class="code-label">输出（沙箱验证）</div><pre>{{ sample.outputData }}</pre></div>
                </div>
              </article>
            </div>
          </section>
          </div>
        </article>
        </template>
        <template #workspace>
        <section class="content-panel inspector" aria-label="解题与评测">
          <nav aria-label="审核内容">
            <button v-for="name in ['STD 标程', '解题思路', '测试数据']" :key="name"
              :disabled="name === '测试数据' ? !final : name === '解题思路' && !preview"
              :aria-pressed="tab === name" @click="tab = name">{{ name }}</button>
          </nav>
          <CodeEditor v-if="!preview" model-value="" :language="task.referenceLanguages?.[0] || task.targetLanguages?.[0] || 'CPP17'"
            disabled :height="560" aria-label="空白标程" status-text="只读" />
          <div v-else-if="tab === '解题思路'" class="panel-body">
            <h2>算法思路</h2>
            <StatementRenderer :source="preview.algorithm || '未提供算法说明'" format="MARKDOWN" />
            <h2>正确性证明</h2>
            <StatementRenderer :source="preview.proof || '未提供证明'" format="MARKDOWN" />
            <template v-if="complexity"><h2>复杂度</h2><StatementRenderer :source="complexity" format="MARKDOWN" /></template>
          </div>
          <div v-else-if="tab === 'STD 标程'" class="reference-source">
            <p v-if="!preview.references?.length">当前版本没有可查看的标程。</p>
            <section v-for="std in preview.references" :key="std.language">
              <CodeEditor :model-value="std.sourceCode" :language="std.language" disabled
                :height="560" aria-label="只读标程" status-text="STD · 只读" />
            </section>
          </div>
          <div v-else class="panel-body">
            <ReviewTestCases v-if="final && task.problemKey" :key="task.problemKey" :problem-key="task.problemKey" :purposes="preview.casePurposes" />
            <p v-else>当前版本缺少测试数据关联信息。</p>
          </div>
        </section>
        </template>
      </ProblemWorkspaceLayout>
  </section>
</template>

<style scoped>
.review-page { min-width: 0; overflow-wrap: anywhere; }
.empty-statement { min-height:clamp(110px, 17vh, 200px); }
.empty-sample pre { min-height:88px; }
nav button:disabled { opacity:.55; cursor:not-allowed; }
.review-head { display:flex; align-items:center; justify-content:space-between; gap:18px; flex-wrap:wrap; }
h1 { font-size:clamp(23px, 2.2vw, 32px); margin:5px 0; }
.review-page :deep(.problem-layout) { display:grid; grid-template-columns:minmax(0,calc((100% - 12px) * var(--split) / 100)) 12px minmax(0,1fr); gap:0; align-items:stretch; }
.review-page :deep(.workspace-divider) { display:grid; place-items:center; cursor:col-resize; touch-action:none; }
.review-page :deep(.workspace-divider span) { width:4px; height:42px; border-radius:4px; background:var(--line-strong); }
.reader,.inspector { min-width:0; max-height:calc(100dvh - 228px); min-height:300px; overflow:auto; }
@media(min-width:851px) {
  .review-page:not(:has(.review-head)) { --panel-space: 164px; }
  .review-page:has(.review-head .button) { --panel-space: 260px; }
  .reader,.inspector { height:calc(100dvh - var(--panel-space, 220px)); max-height:none; }
  .inspector { display:flex; flex-direction:column; }
  .inspector nav { flex:none; }
  .reference-source,.reference-source > section:only-child { display:contents; }
  .inspector :deep(.code-editor-shell:not(.is-fullscreen)) { display:flex; flex-direction:column; flex:1; min-height:280px; }
  .inspector :deep(.code-editor-shell:not(.is-fullscreen) .editor-stage) { flex:1; min-height:150px; }
}
.panel-body { padding:22px; }
h2 { font-size:17px; margin:22px 0 10px; }
.panel-body > h2:first-child,.panel-body section h2 { margin-top:0; }
pre { background:var(--surface-muted); color:var(--text); padding:14px; overflow:auto; border-radius:8px; font-size:13px; line-height:1.65; }
nav { position:sticky; top:0; z-index:1; display:flex; background:var(--surface); border-bottom:1px solid var(--line); }
nav button { flex:1; padding:16px 2px; color:var(--muted); background:none; border-bottom:3px solid transparent; font-weight:600; }
nav button[aria-pressed=true] { color:var(--primary); border-color:currentColor; }
@media(max-width:850px) {
  .review-page :deep(.problem-layout) { grid-template-columns:minmax(0,1fr); gap:14px; }
  .review-page :deep(.workspace-divider) { display:none; }
  .reader,.inspector { max-height:none; min-height:0; }
  .panel-body { padding:16px; }
}
</style>
