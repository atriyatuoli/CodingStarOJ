<script setup lang="ts">
import { computed, ref } from 'vue';
import { RouterLink, RouterView, useRoute, useRouter } from 'vue-router';
import { useAiHealthStore } from './stores/aiHealth';
import { useAuthStore } from './stores/auth';

const router = useRouter();
const route = useRoute();
const auth = useAuthStore();
const aiHealth = useAiHealthStore();
const isProblemWorkspace = computed(() => route.path.startsWith('/problems/') || route.name === 'contest-problem' || route.name === 'ai-problem-review');
const isAdminArea = computed(() => route.path.startsWith('/admin'));
const signingOut = ref(false);
const logoutError = ref('');

async function signOut() {
  if (signingOut.value) return;
  signingOut.value = true;
  logoutError.value = '';
  try {
    await auth.logout();
    await router.push('/login');
  } catch {
    logoutError.value = '退出尚未完成，请稍后重试。';
  } finally {
    signingOut.value = false;
  }
}
</script>

<template>
  <div :class="['app-shell', { 'problem-shell': isProblemWorkspace }]">
    <header class="site-header">
      <div class="site-header-inner">
        <RouterLink to="/" class="brand-lockup" aria-label="CodingStarOJ 首页">
          <span class="brand-mark">CS</span>
          <span class="brand-copy">
            <strong>CodingStarOJ</strong>
            <small>在线判题平台</small>
          </span>
        </RouterLink>

        <nav class="primary-nav" aria-label="主导航">
          <RouterLink to="/" :class="{ active: !isAdminArea && route.path === '/' }">题库</RouterLink>
          <RouterLink v-if="auth.user?.role === 'STUDENT'" to="/assignments">我的作业</RouterLink>
          <RouterLink to="/submissions" :class="{ active: route.path.startsWith('/submissions') }">我的提交</RouterLink>
          <RouterLink v-if="auth.user && !auth.isTeacher" to="/coach" :class="{ active: route.path === '/coach' }">解题教练</RouterLink>
          <RouterLink to="/contests" :class="{ active: route.path.startsWith('/contests') }">竞赛</RouterLink>
          <RouterLink v-if="auth.isTeacher" to="/admin" :class="{ active: isAdminArea }">管理后台</RouterLink>
        </nav>

        <div class="header-actions">
          <span class="judge-status"><i aria-hidden="true" />评测服务正常</span>
          <button
            v-if="auth.isTeacher"
            type="button"
            :class="['ai-status', `ai-status-${aiHealth.aiHealthStatus.toLowerCase()}`]"
            :title="aiHealth.aiHealthMessage || '检查 Agent 和判题沙箱是否就绪，不调用模型；模型能力需在出题页面单独检查。'"
            :disabled="aiHealth.aiHealthStatus === 'CHECKING'"
            @click="aiHealth.checkAiHealth()"
            aria-live="polite"
          >
            <i aria-hidden="true" />{{ aiHealth.aiHealthStatus === 'UP' ? '出题服务就绪' : aiHealth.aiHealthStatus === 'DOWN' ? '出题服务未就绪' : aiHealth.aiHealthStatus === 'CHECKING' ? '检查就绪状态中' : '检查出题服务' }}
          </button>
          <template v-if="auth.user">
            <span class="user-chip">
              <span class="user-avatar">{{ auth.user.nickname.slice(0, 1) }}</span>
              <span>{{ auth.user.nickname }}</span>
              <small>{{ auth.isTeacher ? '教师' : '学生' }}</small>
            </span>
            <button type="button" class="header-logout" :disabled="signingOut" @click="signOut">{{ signingOut ? '退出中...' : '退出' }}</button>
          </template>
        </div>
      </div>
    </header>

    <main class="site-main">
      <div v-if="logoutError && auth.user" class="alert alert-error" role="alert">{{ logoutError }}</div>
      <RouterView />
    </main>
  </div>
</template>
