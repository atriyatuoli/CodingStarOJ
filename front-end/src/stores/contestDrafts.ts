import { defineStore } from 'pinia';
import { ref } from 'vue';
import type { ContestScoringMode } from '../types';

export const emptyContestForm = () => ({
  title: '', description: '', scoringMode: 'ICPC' as ContestScoringMode,
  startAt: '', endAt: '', registrationStartAt: '', registrationEndAt: '', freezeAt: '',
  problemsPublic: false, rows: [] as { problemKey: string; score: number }[]
});

type Form = ReturnType<typeof emptyContestForm>;
export interface ContestDraft {
  changes: Partial<Form>;
  intent?: { content: string; key: string };
}

export const useContestDrafts = defineStore('contestDrafts', () => {
  const drafts = ref<Record<string, ContestDraft>>({});
  const storageAvailable = ref(true);
  const read = (key: string): ContestDraft | undefined => {
    if (drafts.value[key]) return drafts.value[key];
    try {
      const value = sessionStorage.getItem(key);
      if (value) return drafts.value[key] = JSON.parse(value);
    } catch { storageAvailable.value = false; }
  };
  const write = (key: string, draft?: ContestDraft) => {
    if (draft) drafts.value[key] = draft;
    else delete drafts.value[key];
    try {
      if (draft) sessionStorage.setItem(key, JSON.stringify(draft));
      else sessionStorage.removeItem(key);
      storageAvailable.value = true;
    } catch { storageAvailable.value = false; }
  };
  return { read, write, storageAvailable };
});
