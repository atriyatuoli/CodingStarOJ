<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { errorMessage, listCoachAssignments, listManagedProblems, removeCoachAssignment, saveCoachAssignment } from '../../api/client';
import type { CoachAssignment, ProblemAdminSummary } from '../../types';

const rows = ref<CoachAssignment[]>([]);
const catalog = ref<ProblemAdminSummary[]>([]);
const empty = () => ({ title: '', usernames: '', problemIds: [] as number[], startsAt: '', endsAt: '' });
const form = ref(empty());
const editing = ref<number>();
const deleting = ref<number>();
const busy = ref(false);
const error = ref('');
const notice = ref('');
const split = (value: string) => [...new Set(value.trim().split(/[\s,，]+/).filter(Boolean))];
const usernames = computed(() => split(form.value.usernames));
const localTime = (iso: string) => {
  const date = new Date(iso);
  return new Date(date.getTime() - date.getTimezoneOffset() * 60000).toISOString().slice(0, 16);
};
const reset = () => { editing.value = undefined; form.value = empty(); };
const edit = (row: CoachAssignment) => {
  editing.value = row.id;
  form.value = { title: row.title, usernames: row.usernames.join('\n'), problemIds: [...row.problemIds],
    startsAt: localTime(row.startsAt), endsAt: localTime(row.endsAt) };
  error.value = '';
  notice.value = '';
};
const load = async () => {
  try { [rows.value, catalog.value] = await Promise.all([listCoachAssignments(), listManagedProblems()]); }
  catch (cause) { error.value = errorMessage(cause, '无法读取作业限制。'); }
};
const save = async () => {
  if (busy.value) return;
  error.value = ''; notice.value = '';
  const starts = new Date(form.value.startsAt), ends = new Date(form.value.endsAt);
  if (!(starts < ends) || !usernames.value.length || !form.value.problemIds.length) {
    error.value = '请填写学生和题目，并确保截止时间晚于开始时间。'; return;
  }
  busy.value = true;
  try {
    await saveCoachAssignment({ title: form.value.title.trim(), usernames: usernames.value, problemIds: form.value.problemIds,
      startsAt: starts.toISOString(), endsAt: ends.toISOString() }, editing.value);
    reset(); notice.value = '作业限制已保存。'; await load();
  } catch (cause) { error.value = errorMessage(cause, '保存失败。'); }
  finally { busy.value = false; }
};
const remove = async (id: number) => {
  if (busy.value) return;
  busy.value = true; error.value = ''; notice.value = '';
  try {
    await removeCoachAssignment(id);
    deleting.value = undefined;
    if (editing.value === id) reset();
    notice.value = '已撤销此项限制。'; await load();
  } catch (cause) { error.value = errorMessage(cause, '撤销失败。'); }
  finally { busy.value = false; }
};
onMounted(load);
</script>
<template>
  <div class="page-stack">
    <header class="admin-page-header">
      <div>
        <RouterLink to="/admin" class="back-link">← 返回管理后台</RouterLink>
        <h1>作业辅导限制</h1>
      </div>
    </header>
    <form class="content-panel coach-form" @submit.prevent="save">
      <h2>{{ editing === undefined ? '登记作业' : '编辑作业' }}</h2>
      <label>作业名称<input v-model="form.title" required maxlength="120" /></label>
      <label>学生账号（每行一个）<textarea v-model="form.usernames" required rows="3"></textarea></label>
      <label>选择受限题目（可多选）
        <select v-model="form.problemIds" required multiple size="6">
          <option v-for="problem in catalog" :key="problem.id" :value="problem.domainId"
            :disabled="problem.archived || !Number.isSafeInteger(problem.domainId)">
            {{ problem.title }} · {{ problem.id }}{{ problem.archived ? '（已归档）' : '' }}
          </option>
        </select>
      </label>
      <label>开始时间<input v-model="form.startsAt" type="datetime-local" required /></label>
      <label>截止时间<input v-model="form.endsAt" type="datetime-local" required /></label>
      <p>将限制 {{ usernames.length }} 名学生使用 {{ form.problemIds.length }} 道题的解题教练。时间按浏览器本地时区填写。</p>
      <div><button class="button button-primary" :disabled="busy">保存限制</button>
        <button v-if="editing !== undefined" class="button" type="button" :disabled="busy" @click="reset">取消编辑</button></div>
    </form>
    <p v-if="error" role="alert">{{ error }}</p><p v-if="notice" role="status">{{ notice }}</p>
    <section class="content-panel"><h2>已登记的作业</h2>
      <p v-if="!rows.length">暂无登记。</p>
      <article v-for="row in rows" :key="row.id">
        <h3>{{ row.title }}</h3>
        <p>{{ new Date(row.startsAt).toLocaleString() }} 至 {{ new Date(row.endsAt).toLocaleString() }} · {{ row.usernames.length }} 名学生 · {{ row.problemIds.length }} 道题</p>
        <button class="button" :disabled="busy" @click="edit(row)">编辑</button>
        <button v-if="deleting !== row.id" class="button" :disabled="busy" @click="deleting = row.id">撤销限制</button>
        <template v-else><button class="button" :disabled="busy" @click="remove(row.id)">确认撤销此项限制</button>
          <button class="button" :disabled="busy" @click="deleting = undefined">取消</button></template>
      </article>
    </section>
  </div>
</template>
<style scoped>
.coach-form { display: grid; gap: 1rem; }
.coach-form label { display: grid; gap: .3rem; }
</style>
