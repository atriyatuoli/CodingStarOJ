<script setup lang="ts">
import { computed, defineAsyncComponent } from 'vue';
import type { AiProblemGenerationPreview } from '../../types';

const StatementRenderer = defineAsyncComponent(() => import('../../statement/StatementRenderer.vue'));
const props = defineProps<{ preview: AiProblemGenerationPreview }>();
const statement = computed(() => {
  const p = props.preview;
  const body = p.statement || p.description || '';
  // Earlier drafts sometimes stored only the description in the main field.
  const sections = [['输入格式', p.inputDescription], ['输出格式', p.outputDescription], ['数据范围', p.constraints]];
  return [body, ...sections.filter(([heading, value]) => value && !body.includes(`## ${heading}\n`))
    .map(([heading, value]) => `## ${heading}\n\n${value}`)].join('\n\n');
});
</script>

<template>
  <StatementRenderer :source="statement" format="MARKDOWN" compact />
</template>
