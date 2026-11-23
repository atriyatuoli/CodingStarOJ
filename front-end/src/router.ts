import { createRouter, createWebHistory } from 'vue-router';
import LoginPage from './pages/LoginPage.vue';
import ContestDetailPage from './pages/ContestDetailPage.vue';
import ContestEditorPage from './pages/ContestEditorPage.vue';
import ContestLeaderboardPage from './pages/ContestLeaderboardPage.vue';
import ContestListPage from './pages/ContestListPage.vue';
import ContestManagementPage from './pages/ContestManagementPage.vue';
import ContestProblemPage from './pages/ContestProblemPage.vue';
import ProblemEditorPage from './pages/ProblemEditorPage.vue';
import ProblemDetailPage from './pages/ProblemDetailPage.vue';
import ProblemListPage from './pages/ProblemListPage.vue';
import ProblemManagementPage from './pages/ProblemManagementPage.vue';
import AiProblemGenerationPage from './pages/AiProblemGenerationPage.vue';
import MySubmissionsPage from './pages/MySubmissionsPage.vue';
import SubmissionDetailPage from './pages/SubmissionDetailPage.vue';
import CoachAssignmentsPage from './pages/CoachAssignmentsPage.vue';
import { restoreSession, useAuth } from './stores/auth';

const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/login', component: LoginPage, meta: { public: true } },
    { path: '/', component: ProblemListPage },
    { path: '/problems/:id', component: ProblemDetailPage, props: true },
    { path: '/contests', name: 'contest-list', component: ContestListPage, meta: { public: true } },
    { path: '/contests/:contestId', name: 'contest-detail', component: ContestDetailPage, props: true, meta: { public: true } },
    { path: '/contests/:contestId/leaderboard', name: 'contest-leaderboard', component: ContestLeaderboardPage, props: true, meta: { public: true } },
    { path: '/contests/:contestId/problems/:problemKey', name: 'contest-problem', component: ContestProblemPage, props: true },
    // 列表必须排在 /submissions/:id 之前不会被误匹配——vue-router 按路径特异性打分，
    // 静态段优先于参数段，所以 /submissions 命中的是列表而不是 id 为空的详情。
    { path: '/submissions', name: 'my-submissions', component: MySubmissionsPage },
    { path: '/submissions/:id', component: SubmissionDetailPage, props: true },
    { path: '/admin/problems', name: 'problem-management', component: ProblemManagementPage, meta: { teacher: true } },
    { path: '/admin/coach/assignments', component: CoachAssignmentsPage, meta: { teacher: true } },
    { path: '/admin/contests', name: 'contest-management', component: ContestManagementPage, meta: { teacher: true } },
    { path: '/admin/contests/new', name: 'contest-create', component: ContestEditorPage, meta: { teacher: true } },
    { path: '/admin/contests/:contestId/edit', name: 'contest-edit', component: ContestEditorPage, props: true, meta: { teacher: true } },
    { path: '/admin/problem-generations/new', name: 'ai-problem-generation', component: AiProblemGenerationPage, meta: { teacher: true } },
    { path: '/admin/problems/new', name: 'problem-create', component: ProblemEditorPage, meta: { teacher: true } },
    { path: '/admin/problems/:id/edit', name: 'problem-edit', component: ProblemEditorPage, props: true, meta: { teacher: true } }
  ]
});

// Guards are a convenience for redirecting to the login page; the backend enforces
// authorization independently on every /api call.
router.beforeEach(async (to) => {
  await restoreSession();
  const { isAuthenticated, isTeacher } = useAuth();

  if (to.meta.public) {
    return isAuthenticated.value && to.path === '/login' ? { path: '/' } : true;
  }
  if (!isAuthenticated.value) {
    return { path: '/login', query: to.fullPath === '/' ? {} : { redirect: to.fullPath } };
  }
  if (to.meta.teacher && !isTeacher.value) return { path: '/' };
  return true;
});

export default router;
