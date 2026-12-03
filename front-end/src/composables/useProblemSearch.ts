import { computed, reactive, ref, watch } from 'vue';
import { useRoute, useRouter, type LocationQuery } from 'vue-router';
import { errorMessage, listProblems } from '../api/client';
import type { ProblemDifficulty, ProblemPersonalStatus, ProblemSummary } from '../types';

interface Filters {
  keyword: string;
  difficulty: ProblemDifficulty | '';
  tagCodes: string[];
  favoriteOnly: boolean;
  solvedOnly: boolean;
}

const problemNumberOrder = new Intl.Collator('en', { numeric: true });

const readFilters = (query: LocationQuery): Filters => {
  const difficulty = query.difficulty;
  const tags = Array.isArray(query.tag) ? query.tag : [query.tag];
  return {
    keyword: typeof query.keyword === 'string' ? query.keyword.trim() : '',
    difficulty: difficulty === 'EASY' || difficulty === 'MEDIUM' || difficulty === 'HARD' || difficulty === 'UNSET' ? difficulty : '',
    tagCodes: [...new Set(tags.filter((tag): tag is string => Boolean(tag)))],
    favoriteOnly: query.favoriteOnly === 'true',
    solvedOnly: query.solvedOnly === 'true'
  };
};

export const useProblemSearch = () => {
  const route = useRoute();
  const router = useRouter();
  const bankPath = route.path;
  const applied = computed(() => readFilters(route.query));
  const draft = reactive({ ...applied.value, tagCodes: [...applied.value.tagCodes] });
  const problems = ref<ProblemSummary[]>([]);
  const loading = ref(false);
  const error = ref('');
  const pendingChanges = computed(() => JSON.stringify(draft) !== JSON.stringify(applied.value));
  let latestRequest = 0;
  const load = async (filters: Filters) => {
    const request = ++latestRequest;
    problems.value = [];
    loading.value = true;
    error.value = '';
    try {
      const matches = await listProblems({ ...filters, difficulty: filters.difficulty || undefined });
      if (request === latestRequest) {
        problems.value = matches.sort((first, second) => problemNumberOrder.compare(first.id, second.id));
      }
    } catch (reason) {
      if (request === latestRequest) error.value = errorMessage(reason, '题库数据加载失败');
    } finally {
      if (request === latestRequest) loading.value = false;
    }
  };
  watch(applied, (filters) => {
    if (route.path !== bankPath) return;
    Object.assign(draft, filters, { tagCodes: [...filters.tagCodes] });
    void load(filters);
  }, { immediate: true });

  const clear = () => Object.assign(draft, readFilters({}));
  const search = async () => {
    const target = {
      path: bankPath, hash: route.hash,
      query: {
        ...route.query,
        keyword: draft.keyword.trim() || undefined,
        difficulty: draft.difficulty || undefined,
        tag: draft.tagCodes.length ? [...draft.tagCodes] : undefined,
        favoriteOnly: draft.favoriteOnly ? 'true' : undefined,
        solvedOnly: draft.solvedOnly ? 'true' : undefined
      }
    };
    if (router.resolve(target).fullPath === route.fullPath) {
      draft.keyword = applied.value.keyword;
      await load(applied.value);
    } else {
      await router.push(target);
    }
  };
  const retry = () => load(applied.value);
  const updatePersonalStatus = (id: string, status: ProblemPersonalStatus) => {
    if (loading.value) {
      void retry();
    } else if (applied.value.favoriteOnly && !status.favorite) {
      problems.value = problems.value.filter((problem) => problem.id !== id);
    } else {
      const current = problems.value.find((problem) => problem.id === id);
      if (current) Object.assign(current, status);
    }
  };
  return { draft, problems, loading, error, pendingChanges, search, clear, retry, updatePersonalStatus };
};
