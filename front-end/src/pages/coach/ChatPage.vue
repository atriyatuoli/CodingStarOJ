<script setup lang="ts">
import { useRoute } from 'vue-router';
import ChatPanel from '../../components/coach/ChatPanel.vue';
import { renderStatement } from '../../statement/statementRenderer';
import { useAuthStore } from '../../stores/auth';
const route = useRoute();
const auth = useAuthStore();
</script>

<template>
  <ChatPanel :key="route.fullPath + auth.user?.username" :topic="String(route.query.problem || '')">
    <template #markdown="{ text }">
      <div class="statement-renderer" v-html="renderStatement(text, 'MARKDOWN')" />
    </template>
  </ChatPanel>
</template>
