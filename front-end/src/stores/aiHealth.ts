import { defineStore } from 'pinia';
import { ref, watch } from 'vue';
import { checkAiProblemGenerationHealth } from '../api/client';
import type { AiProblemGenerationHealthStatus } from '../types';
import { useAuthStore } from './auth';

export const useAiHealthStore = defineStore('aiHealth', () => {
  const auth = useAuthStore();
  const aiHealthStatus = ref<AiProblemGenerationHealthStatus | 'UNKNOWN' | 'CHECKING'>('UNKNOWN');
  const aiHealthMessage = ref('');
  let pendingCheck: Promise<void> | undefined;

  watch(() => auth.sessionRevision, () => {
    pendingCheck = undefined;
    aiHealthStatus.value = 'UNKNOWN';
    aiHealthMessage.value = '';
  }, { flush: 'sync' });

  const checkAiHealth = async () => {
    if (!auth.isTeacher) return;
    if (!pendingCheck) {
      const revision = auth.sessionRevision;
      aiHealthStatus.value = 'CHECKING';
      aiHealthMessage.value = '正在检查出题服务就绪状态';
      pendingCheck = checkAiProblemGenerationHealth()
        .then((result) => {
          if (revision !== auth.sessionRevision) return;
          aiHealthStatus.value = result.status;
          aiHealthMessage.value = result.message;
        })
        .catch(() => {
          if (revision !== auth.sessionRevision) return;
          aiHealthStatus.value = 'DOWN';
          aiHealthMessage.value = '出题服务就绪状态暂不可用';
        })
        .finally(() => {
          if (revision === auth.sessionRevision) pendingCheck = undefined;
        });
    }
    await pendingCheck;
  };

  return { aiHealthStatus, aiHealthMessage, checkAiHealth };
});
