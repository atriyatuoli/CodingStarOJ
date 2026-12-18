<script setup lang="ts">
import { computed, ref } from 'vue';
import type { ProblemTag, ProblemTagCategory } from '../../types';

const props = defineProps<{ tags: ProblemTag[]; modelValue: string[]; loading: boolean; error: string }>();
const emit = defineEmits<{
  'update:modelValue': [codes: string[]];
  retry: [];
}>();
const dialog = ref<HTMLDialogElement | null>(null);
const term = ref('');
const staged = ref<string[]>([]);
const categories: Record<ProblemTagCategory, string> = {
  ALGORITHM: '算法', DATA_STRUCTURE: '数据结构', TECHNIQUE: '技巧', SYNTAX: '语法'
};
const groups = computed(() => {
  const query = term.value.trim().toLowerCase();
  return Object.entries(categories).map(([category, name]) => ({
    name,
    tags: props.tags.filter((tag) => tag.category === category &&
      [tag.displayName, tag.code].some((value) => value.toLowerCase().includes(query)))
  })).filter((group) => group.tags.length);
});
const open = () => {
  staged.value = [...props.modelValue];
  term.value = '';
  dialog.value?.showModal();
};
const confirm = () => {
  emit('update:modelValue', [...staged.value]);
  dialog.value?.close();
};
</script>

<template>
  <button type="button" class="button button-secondary" aria-haspopup="dialog" @click="open">选择知识点</button>
  <Teleport to="body">
    <dialog ref="dialog" class="tag-dialog" aria-labelledby="tag-dialog-title">
      <header><h2 id="tag-dialog-title">选择知识点</h2><span>已选 {{ staged.length }} 项</span></header>
      <input v-model="term" type="search" aria-label="搜索知识点" placeholder="搜索知识点名称或代码" autofocus />
      <div class="tag-groups">
        <p v-if="loading" role="status">正在加载知识点…</p>
        <p v-else-if="error" role="alert">{{ error }} <button type="button" @click="emit('retry')">重试</button></p>
        <p v-else-if="!groups.length" role="status">{{ term ? '没有匹配的知识点' : '暂无知识点' }}</p>
        <fieldset v-for="group in groups" :key="group.name">
          <legend>{{ group.name }}</legend>
          <div class="tag-options">
            <label v-for="tag in group.tags" :key="tag.code">
              <input v-model="staged" type="checkbox" :value="tag.code" /> {{ tag.displayName }}
            </label>
          </div>
        </fieldset>
      </div>
      <footer>
        <button type="button" class="button button-secondary" @click="dialog?.close()">取消</button>
        <button type="button" class="button button-primary" @click="confirm">确认</button>
      </footer>
    </dialog>
  </Teleport>
</template>

<style scoped>
.tag-dialog {
  width: min(36rem, calc(100% - 2rem));
  max-height: min(75dvh, 42rem);
  margin: auto;
  padding: 1.25rem;
  border: 1px solid var(--border);
  border-radius: var(--radius-lg);
  background: var(--surface-0);
  color: var(--text-primary);
  box-shadow: var(--shadow-lg);
}
.tag-dialog[open] { display: flex; flex-direction: column; gap: 1rem; }
.tag-dialog::backdrop { background: rgb(15 23 42 / 45%); }
.tag-dialog header, .tag-dialog footer { display: flex; align-items: center; gap: .5rem; }
.tag-dialog header { justify-content: space-between; }
.tag-dialog h2 { margin: 0; font-size: var(--text-lg); }
.tag-dialog header span, .tag-groups p { color: var(--text-secondary); font-size: var(--text-sm); }
.tag-dialog input[type="search"] { flex: none; width: 100%; padding: .6rem .75rem; border: 1px solid var(--border-strong); border-radius: var(--radius-sm); }
.tag-groups { display: grid; gap: 1rem; overflow-y: auto; }
.tag-groups fieldset { padding: 0; margin: 0; border: 0; min-width: 0; }
.tag-groups legend { margin-bottom: .4rem; font-weight: 650; }
.tag-options { display: flex; flex-wrap: wrap; gap: .4rem; }
.tag-options label { padding: .35rem .6rem; border: 1px solid var(--border); border-radius: var(--radius-sm); cursor: pointer; font-size: var(--text-sm); }
.tag-options label:has(:checked) { background: var(--accent-soft); border-color: var(--accent-border); }
.tag-dialog footer { border-top: 1px solid var(--border); padding-top: .8rem; justify-content: flex-end; }
</style>
