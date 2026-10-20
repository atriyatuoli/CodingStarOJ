<script setup lang="ts">
import { computed } from 'vue';
import type { ProblemStatementFormat } from '../types';
import { normalizeStatementFormat, renderStatement } from './statementRenderer';

const props = withDefaults(defineProps<{
  source: string;
  format?: ProblemStatementFormat;
  compact?: boolean;
}>(), {
  format: 'PLAIN',
  compact: false
});

const html = computed(() => renderStatement(props.source, normalizeStatementFormat(props.format)));
</script>

<template>
  <article :class="['statement-renderer', { compact }]" v-html="html" />
</template>
