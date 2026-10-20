import { computed, readonly, ref } from 'vue';
import { checkAiProblemGenerationHealth, getCurrentUser, login as loginRequest, logout as logoutRequest, register as registerRequest, setUnauthorizedHandler } from '../api/client';
import type { AiProblemGenerationHealthStatus, CurrentUser, LoginRequest, RegisterRequest } from '../types';

const currentUser = ref<CurrentUser | null>(null);
const resolved = ref(false);
const aiHealthStatus = ref<AiProblemGenerationHealthStatus | 'UNKNOWN' | 'CHECKING'>('UNKNOWN');
const aiHealthMessage = ref('');
let aiHealthCheckId = 0;
let pendingRestore: Promise<void> | undefined;

function resetAiHealth() {
  aiHealthCheckId += 1;
  aiHealthStatus.value = 'UNKNOWN';
  aiHealthMessage.value = '';
}

async function checkAiHealth() {
  if (currentUser.value?.role !== 'TEACHER') {
    resetAiHealth();
    return;
  }
  const checkId = ++aiHealthCheckId;
  aiHealthStatus.value = 'CHECKING';
  aiHealthMessage.value = '正在检测 AI 可用性';
  try {
    const result = await checkAiProblemGenerationHealth();
    if (checkId !== aiHealthCheckId || currentUser.value?.role !== 'TEACHER') return;
    aiHealthStatus.value = result.status;
    aiHealthMessage.value = result.message;
  } catch {
    if (checkId !== aiHealthCheckId || currentUser.value?.role !== 'TEACHER') return;
    aiHealthStatus.value = 'DOWN';
    aiHealthMessage.value = 'AI 暂不可用';
  }
}

function scheduleAiHealthCheck() {
  if (currentUser.value?.role === 'TEACHER') void checkAiHealth();
  else resetAiHealth();
}

setUnauthorizedHandler(() => {
  currentUser.value = null;
  resolved.value = true;
  resetAiHealth();
});

/**
 * Restores the session from the backend once per page load. The server session cookie is the
 * source of truth, so a stale client cache can never grant access on its own.
 */
export function restoreSession() {
  if (resolved.value) return Promise.resolve();
  if (!pendingRestore) {
    pendingRestore = getCurrentUser()
      .then((user) => {
        currentUser.value = user;
        scheduleAiHealthCheck();
      })
      .catch(() => {
        currentUser.value = null;
        resetAiHealth();
      })
      .finally(() => {
        resolved.value = true;
        pendingRestore = undefined;
      });
  }
  return pendingRestore;
}

export function useAuth() {
  return {
    user: readonly(currentUser),
    isAuthenticated: computed(() => currentUser.value !== null),
    isTeacher: computed(() => currentUser.value?.role === 'TEACHER'),
    async login(payload: LoginRequest) {
      currentUser.value = await loginRequest(payload);
      resolved.value = true;
      scheduleAiHealthCheck();
      return currentUser.value;
    },
    async register(payload: RegisterRequest) {
      currentUser.value = await registerRequest(payload);
      resolved.value = true;
      scheduleAiHealthCheck();
      return currentUser.value;
    },
    async logout() {
      try {
        await logoutRequest();
      } finally {
        currentUser.value = null;
        resolved.value = true;
        resetAiHealth();
      }
    },
    aiHealthStatus: readonly(aiHealthStatus),
    aiHealthMessage: readonly(aiHealthMessage),
    checkAiHealth
  };
}
