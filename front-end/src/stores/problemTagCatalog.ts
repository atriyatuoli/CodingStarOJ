import { defineStore } from 'pinia';
import { ref, watch } from 'vue';
import { listProblemTags } from '../api/client';
import type { ProblemTag } from '../types';
import { useAuthStore } from './auth';

export const useProblemTagCatalogStore = defineStore('problemTagCatalog', () => {
  const auth = useAuthStore();
  const tags = ref<ProblemTag[]>([]);
  const error = ref('');
  const status = ref<'idle' | 'loading' | 'ready' | 'error'>('idle');
  let pending: Promise<void> | undefined;

  let generation = 0;
  function invalidate() {
    generation++;
    pending = undefined;
    tags.value = [];
    error.value = '';
    status.value = 'idle';
  }
  watch(() => auth.sessionRevision, invalidate, { flush: 'sync' });

  const load = () => {
    if (status.value === 'ready') return Promise.resolve();
    if (pending) return pending;
    const revision = generation;
    status.value = 'loading';
    error.value = '';
    pending = listProblemTags().then(result => {
      if (generation !== revision) return;
      tags.value = result;
      status.value = 'ready';
    }).catch(reason => {
      if (generation !== revision) return;
      error.value = reason instanceof Error ? reason.message : '知识点加载失败';
      status.value = 'error';
    }).finally(() => {
      if (generation === revision) pending = undefined;
    });
    return pending;
  };

  return { tags, status, error, load, invalidate };
});
