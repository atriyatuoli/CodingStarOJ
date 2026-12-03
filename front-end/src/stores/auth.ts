import { computed, ref } from 'vue';
import { defineStore } from 'pinia';
import { getCurrentUser, login as loginRequest, logout as logoutRequest, register as registerRequest, setUnauthorizedHandler } from '../api/client';
import type { CurrentUser, LoginRequest, RegisterRequest } from '../types';

export const useAuthStore = defineStore('auth', () => {
  const user = ref<CurrentUser | null>(null);
  const isAuthenticated = computed(() => user.value !== null);
  const isTeacher = computed(() => user.value?.role === 'TEACHER');
  const sessionRevision = ref(0);
  const resolved = ref(false);
  let pendingRestore: Promise<void> | undefined;
  let identityIntent = 0;

  const acceptSession = (identity: CurrentUser | null) => {
    user.value = identity;
    resolved.value = true;
    sessionRevision.value++;
    setUnauthorizedHandler(() => acceptSession(null));
  };
  setUnauthorizedHandler(() => acceptSession(null));

  const restoreSession = async () => {
    if (resolved.value) return;
    if (!pendingRestore) {
      const revision = sessionRevision.value;
      pendingRestore = getCurrentUser()
        .then((identity) => {
          if (revision === sessionRevision.value) acceptSession(identity);
        })
        .catch(() => {
          if (revision === sessionRevision.value) acceptSession(null);
        })
        .finally(() => { pendingRestore = undefined; });
    }
    await pendingRestore;
  };

  const authenticate = async (request: Promise<CurrentUser>) => {
    const intent = ++identityIntent;
    const identity = await request;
    if (intent === identityIntent) acceptSession(identity);
    return identity;
  };
  const login = (payload: LoginRequest) => authenticate(loginRequest(payload));
  const register = (payload: RegisterRequest) => authenticate(registerRequest(payload));
  const logout = async () => {
    const intent = ++identityIntent;
    const revision = sessionRevision.value;
    await logoutRequest();
    if (intent === identityIntent && revision === sessionRevision.value) acceptSession(null);
  };

  return { user, isAuthenticated, isTeacher, sessionRevision, resolved, restoreSession, login, register, logout };
});
