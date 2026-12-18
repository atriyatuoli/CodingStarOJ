<script setup lang="ts">
import { computed, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { useAuthStore } from '../../stores/auth';
import type { UserRole } from '../../types';

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();

const mode = ref<'LOGIN' | 'REGISTER'>('LOGIN');
const username = ref('');
const password = ref('');
const nickname = ref('');
const role = ref<UserRole>('STUDENT');
const teacherInviteCode = ref('');
const error = ref('');
const submitting = ref(false);
const isRegister = computed(() => mode.value === 'REGISTER');

function switchMode(next: 'LOGIN' | 'REGISTER') {
  mode.value = next;
  error.value = '';
}

async function submit() {
  if (submitting.value) return;
  submitting.value = true;
  error.value = '';
  try {
    if (isRegister.value) {
      await auth.register({
        username: username.value,
        password: password.value,
        nickname: nickname.value || undefined,
        role: role.value,
        teacherInviteCode: role.value === 'TEACHER' ? teacherInviteCode.value : undefined
      });
    } else {
      await auth.login({ username: username.value, password: password.value });
    }
    const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : '/';
    await router.replace(redirect);
  } catch (reason) {
    error.value = reason instanceof Error ? reason.message : '操作失败，请稍后重试';
  } finally {
    submitting.value = false;
  }
}
</script>

<template>
  <div class="auth-page">
    <section class="auth-intro">
      <span class="brand-mark brand-mark-large">CS</span>
      <p class="page-kicker">CODINGSTAR 在线判题</p>
      <h1>专注代码，<br><span>快速得到结果。</span></h1>
      <p>面向练习与教学的在线判题平台，支持在隔离沙箱中评测 Java 21、C++17、C17 和 Python 3 程序。</p>
      <div class="auth-points">
        <span><i />实时评测</span>
        <span><i />样例与测试点校验</span>
        <span><i />教师题目管理</span>
      </div>
    </section>

    <section class="auth-panel">
      <div class="auth-panel-heading">
        <div>
          <p class="page-kicker">欢迎回来</p>
          <h2>{{ isRegister ? '创建账号' : '登录平台' }}</h2>
        </div>
        <span class="auth-step">{{ isRegister ? '01 / 注册' : '01 / 登录' }}</span>
      </div>

      <div class="auth-switch" role="tablist" aria-label="登录或注册">
        <button type="button" role="tab" :aria-selected="!isRegister" :class="{ active: !isRegister }" @click="switchMode('LOGIN')">登录</button>
        <button type="button" role="tab" :aria-selected="isRegister" :class="{ active: isRegister }" @click="switchMode('REGISTER')">注册</button>
      </div>

      <form class="auth-form" @submit.prevent="submit">
        <label class="form-field"><span>用户名</span><input v-model="username" name="username" autocomplete="username" placeholder="请输入用户名" required /></label>
        <label v-if="isRegister" class="form-field"><span>昵称 <small>可选</small></span><input v-model="nickname" name="nickname" autocomplete="nickname" placeholder="用于展示的昵称" /></label>
        <label class="form-field"><span>密码</span><input v-model="password" type="password" name="password" :autocomplete="isRegister ? 'new-password' : 'current-password'" placeholder="请输入密码" required /></label>

        <fieldset v-if="isRegister" class="form-fieldset">
          <legend>账号身份</legend>
          <div class="role-options">
            <button type="button" :class="{ active: role === 'STUDENT' }" @click="role = 'STUDENT'"><strong>学生</strong><span>提交代码和查看结果</span></button>
            <button type="button" :class="{ active: role === 'TEACHER' }" @click="role = 'TEACHER'"><strong>教师</strong><span>管理题目和评测数据</span></button>
          </div>
        </fieldset>

        <label v-if="isRegister && role === 'TEACHER'" class="form-field"><span>教师邀请码</span><input v-model="teacherInviteCode" name="teacherInviteCode" autocomplete="off" placeholder="请输入邀请码" required /></label>
        <div v-if="error" class="alert alert-error">{{ error }}</div>
        <button class="button button-primary button-block" type="submit" :disabled="submitting">{{ submitting ? '处理中...' : isRegister ? '注册并登录' : '登录' }}</button>
      </form>

      <p class="auth-hint">演示账号：<code>student / student123</code> · <code>teacher / teacher123</code></p>
    </section>
  </div>
</template>
