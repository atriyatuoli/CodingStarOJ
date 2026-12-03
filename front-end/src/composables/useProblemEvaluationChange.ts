import { computed, onBeforeUnmount, ref, watch } from 'vue';
import { getProblemEvaluationChange, resumeProblemEvaluationChange } from '../api/client';
import type { ProblemEvaluationChange } from '../types';

export function useProblemEvaluationChange(problemKey: () => string, onEffective: () => void | Promise<void>) {
  const operation = ref<ProblemEvaluationChange | null>(null);
  const unavailable = ref(false);
  const resuming = ref(false);
  const blocked = computed(() => unavailable.value || Boolean(operation.value && !['APPLIED', 'FAILED'].includes(operation.value.state)));
  let timer: ReturnType<typeof setTimeout> | undefined;
  let revision = 0;
  let disposed = false;

  function accept(next?: ProblemEvaluationChange | null) {
    const previous = operation.value;
    if (previous && next && previous.sequence > next.sequence) return;
    operation.value = next ?? null;
    if (next?.effective && (!previous?.effective || previous.operationId !== next.operationId || (next.state === 'APPLIED' && previous.state !== 'APPLIED'))) {
      void Promise.resolve().then(onEffective).catch(() => { unavailable.value = true; });
    }
  }

  async function refresh() {
    if (timer) clearTimeout(timer);
    const current = ++revision;
    const key = problemKey();
    if (!key) return;
    try {
      const next = await getProblemEvaluationChange(key);
      if (disposed || current !== revision) return;
      accept(next);
      unavailable.value = false;
    } catch {
      if (!disposed && current === revision) unavailable.value = true;
    } finally {
      if (!disposed && current === revision) timer = setTimeout(() => void refresh(), 3000);
    }
  }

  async function resume() {
    const id = operation.value?.operationId;
    if (!id || resuming.value) return;
    resuming.value = true;
    try { accept(await resumeProblemEvaluationChange(problemKey(), id)); }
    catch { unavailable.value = true; }
    finally { resuming.value = false; void refresh(); }
  }

  watch(problemKey, () => {
    operation.value = null;
    unavailable.value = false;
    void refresh();
  }, { immediate: true });
  onBeforeUnmount(() => { disposed = true; revision++; if (timer) clearTimeout(timer); });
  return { operation, unavailable, blocked, resuming, accept, refresh, resume };
}
