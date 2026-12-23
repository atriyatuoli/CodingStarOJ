<script setup lang="ts">
import { useRoute, useRouter } from 'vue-router';
import { computed, ref, onBeforeUnmount } from 'vue';
import { ApiError, createAiProblemGeneration, probeAiProblemGeneration } from '../../api/client';
import type { CreateAiProblemGenerationRequest, AiGenerationLanguage } from '../../types';
import { generationLanguages, referenceLanguage, submissionLanguages } from '../../utils/problemGenerationProgress';
import GenerationTaskList from '../../components/ai/GenerationTaskList.vue';
import ProblemTagPicker from '../../components/problem/ProblemTagPicker.vue';
import { useProblemTagCatalogStore } from '../../stores/problemTagCatalog';

const router = useRouter();
const legacyTask = useRoute().query.task;
if (typeof legacyTask === 'string' && legacyTask) void router.replace({ name:'ai-problem-review', params:{ id:legacyTask } });
let active = true;
onBeforeUnmount(() => { active = false; });
const topicHint = ref('');
const catalog = useProblemTagCatalogStore();
const tagCodes = ref<string[]>([]);
const selectedTags = computed(() => catalog.tags.filter(tag => tagCodes.value.includes(tag.code)));
void catalog.load();
const difficulty = ref<CreateAiProblemGenerationRequest['difficulty']>('MEDIUM');
const targetLanguages = ref<AiGenerationLanguage[]>([...submissionLanguages]);
const stdLanguage = computed(() => referenceLanguage(targetLanguages.value));
const testCaseCount = ref(10);
const additionalRequirements = ref('');
const seed = ref('');
const loading = ref(false);
const error = ref('');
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
function toggleLanguage(language: AiGenerationLanguage) {
  const next = new Set(targetLanguages.value);
  if (next.has(language)) {
    if (next.size === 1) return;
    next.delete(language);
  } else {
    next.add(language);
  }
  targetLanguages.value = [...next];
}

async function start() {
  if (loading.value) return;
  error.value = '';
  if (!topicHint.value.trim() && !tagCodes.value.length) {
    error.value = '请选择知识点或填写题目方向。';
    return;
  }
  if (tagCodes.value.length > 32) {
    error.value = '最多选择 32 个知识点。';
    return;
  }
  if (!Number.isInteger(testCaseCount.value) || testCaseCount.value < 8 || testCaseCount.value > 30) {
    error.value = '正式测试数据数量必须在 8 到 30 之间。';
    return;
  }
  loading.value = true;
  try {
    const payload: CreateAiProblemGenerationRequest = {
      topicHint: topicHint.value.trim(),
      tagCodes: [...tagCodes.value],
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
    if (active) await router.push({ name: 'ai-problem-review', params: { id: created.generationId } });
  } catch (reason) {
    error.value = reason instanceof Error ? reason.message : '自动出题任务创建失败';
  } finally {
    loading.value = false;
  }
}

</script>

<template>
  <div class="page-stack ai-problem-generation-page">
    <header class="admin-page-header">
      <div>
        <RouterLink to="/admin" class="back-link">← 返回管理后台</RouterLink>
        <h1>自动生成 XCPC 题目</h1>
        <p class="page-subtitle">先审核题面、标程与公开样例。初审通过后才生成正式测试数据，发布前还需最终确认。</p>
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
        <div class="requirements">
          <div class="form-field">
            <span>考查知识点</span>
            <div class="problem-meta-badges">
              <ProblemTagPicker v-model="tagCodes" :tags="catalog.tags" :loading="catalog.status === 'loading'"
                :error="catalog.error" @retry="catalog.load()" />
              <button v-for="tag in selectedTags" :key="tag.code" type="button" class="knowledge-tag"
                :aria-label="'移除' + tag.displayName" @click="tagCodes = tagCodes.filter(code => code !== tag.code)">
                {{ tag.displayName }} ×
              </button>
            </div>
            <small>可多选。AI 会围绕所选知识点出题，建题时自动添加对应标签。</small>
          </div>
          <label class="form-field"><span>题目方向 <small v-if="tagCodes.length">可选</small></span><textarea v-model="topicHint" rows="4" placeholder="例如：设计一道关于区间操作和前缀结构的中等难度算法题，适合 XCPC 入门训练。" /></label>
          <div class="form-grid-two">
            <label class="form-field"><span>难度</span><select v-model="difficulty"><option value="EASY">简单</option><option value="MEDIUM">中等</option><option value="HARD">困难</option></select><small v-if="difficulty === 'EASY'">默认按 A+B 级别出题，练习输入输出和基础运算。可在题目方向中指定其他专题。</small></label>
            <label class="form-field"><span>初审后生成的测试组数</span><input v-model.number="testCaseCount" type="number" min="8" max="30" /></label>
          </div>
          <fieldset class="form-fieldset">
            <legend>允许提交的语言</legend>
            <div class="role-options">
              <button v-for="(label, language) in generationLanguages" :key="language" type="button"
                :class="{ active: targetLanguages.includes(language) }"
                :aria-pressed="targetLanguages.includes(language)" @click="toggleLanguage(language)">
                <strong>{{ label }}</strong>
              </button>
            </div>
            <small v-if="stdLanguage">至少选择一种语言。仅用 {{ generationLanguages[stdLanguage] }} 生成主标程和独立解。</small>
          </fieldset>
          <label class="form-field"><span>补充要求 <small>可选</small></span><textarea v-model="additionalRequirements" rows="4" placeholder="例如：题面说明复杂度，样例至少 2 组，测试覆盖边界和重复元素。" /></label>
          <label class="form-field"><span>随机种子 <small>可选</small></span><input v-model="seed" type="text" placeholder="留空则自动生成" /></label>
          <div v-if="error" class="alert alert-error">{{ error }}</div>
          <p class="muted">任务会先保存；AI 服务繁忙时将等待资源，并保留可查询的进度。</p>
          <button class="button button-primary button-block" :disabled="loading" @click="start">{{ loading ? '正在创建任务...' : '开始自动出题' }}</button>
        </div>
      </section>

      <GenerationTaskList :disabled="loading" @revoked="error = '会话已失效，请重新登录。'" />
    </div>
  </div>
</template>

<style scoped>
.requirements { display: grid; gap: 16px; padding: 20px 22px 22px; }
.requirements > * { min-width: 0; margin: 0; }
.requirements .muted { font-size: 13px; line-height: 1.6; }
@media (max-width: 480px) { .requirements { padding: 16px; } }
.model-check { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; margin-top: 12px; }
</style>
