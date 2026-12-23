import { createRouter, createWebHistory } from 'vue-router';
import LoginPage from './pages/auth/LoginPage.vue';
import ContestDetailPage from './pages/contest/ContestDetailPage.vue';
import ContestEditorPage from './pages/contest/ContestEditorPage.vue';
import ContestLeaderboardPage from './pages/contest/ContestLeaderboardPage.vue';
import ContestListPage from './pages/contest/ContestListPage.vue';
import ContestManagementPage from './pages/contest/ContestManagementPage.vue';
import ContestProblemPage from './pages/contest/ContestProblemPage.vue';
import ProblemEditorPage from './pages/problem/ProblemEditorPage.vue';
import ProblemDetailPage from './pages/problem/ProblemDetailPage.vue';
import ProblemListPage from './pages/problem/ProblemListPage.vue';
import ProblemManagementPage from './pages/problem/ProblemManagementPage.vue';
import AiProblemGenerationPage from './pages/ai/AiProblemGenerationPage.vue';
import MySubmissionsPage from './pages/submission/MySubmissionsPage.vue';
import SubmissionDetailPage from './pages/submission/SubmissionDetailPage.vue';
import { useAuthStore } from './stores/auth';

const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/login', component: LoginPage, meta: { public: true } },
    { path: '/', component: ProblemListPage },
    { path: '/assignments', name: 'my-assignments', component: () => import('./pages/assignment/MyAssignmentsPage.vue'), meta: { student: true } },
    { path: '/coach', component: () => import('./pages/coach/ChatPage.vue'), meta: { student: true } },
    { path: '/problems/:id', component: ProblemDetailPage, props: true },
    { path: '/contests', name: 'contest-list', component: ContestListPage, meta: { public: true } },
    { path: '/contests/:contestId', name: 'contest-detail', component: ContestDetailPage, props: true, meta: { public: true } },
    { path: '/contests/:contestId/leaderboard', name: 'contest-leaderboard', component: ContestLeaderboardPage, props: true, meta: { public: true } },
    { path: '/contests/:contestId/problems/:problemKey', name: 'contest-problem', component: ContestProblemPage, props: true },
    // 列表必须排在 /submissions/:id 之前不会被误匹配——vue-router 按路径特异性打分，
    // 静态段优先于参数段，所以 /submissions 命中的是列表而不是 id 为空的详情。
    { path: '/submissions', name: 'my-submissions', component: MySubmissionsPage },
    { path: '/submissions/:id', component: SubmissionDetailPage, props: true },
    { path: '/admin', name: 'admin-home', component: () => import('./pages/AdminHomePage.vue'), meta: { teacher: true } },
    { path: '/admin/problems', name: 'problem-management', component: ProblemManagementPage, meta: { teacher: true } },
    { path: '/admin/problem-tags', name: 'problem-tags', component: () => import('./pages/problem/ProblemTagManagementPage.vue'), meta: { teacher: true } },
    { path: '/admin/assignments', name: 'assignment-management', component: () => import('./pages/assignment/AssignmentManagementPage.vue'), meta: { teacher: true } },
    { path: '/admin/coach/assignments', redirect: '/admin/assignments' },
    { path: '/admin/coach/evaluations', redirect: '/admin' },
    { path: '/admin/contests', name: 'contest-management', component: ContestManagementPage, meta: { teacher: true } },
    { path: '/admin/contests/new', name: 'contest-create', component: ContestEditorPage, meta: { teacher: true } },
    { path: '/admin/contests/:contestId/edit', name: 'contest-edit', component: ContestEditorPage, props: true, meta: { teacher: true } },
    { path: '/admin/problem-generations/new', name: 'ai-problem-generation', component: AiProblemGenerationPage, meta: { teacher: true } },
    { path: '/admin/problem-generations/:id/review', name: 'ai-problem-review', component: () => import('./pages/ai/ProblemTaskPage.vue'), props: true, meta: { teacher: true } },
    { path: '/admin/problems/new', name: 'problem-create', component: ProblemEditorPage, meta: { teacher: true } },
    { path: '/admin/problems/:id/edit', name: 'problem-edit', component: ProblemEditorPage, props: true, meta: { teacher: true } }
  ]
});

// Guards are a convenience for redirecting to the login page; the backend enforces
// authorization independently on every /api call.
router.beforeEach(async (to) => {
  const auth = useAuthStore();
  await auth.restoreSession();

  if (to.meta.public) {
    return auth.isAuthenticated && to.path === '/login' ? { path: '/' } : true;
  }
  if (!auth.isAuthenticated) {
    return { path: '/login', query: to.fullPath === '/' ? {} : { redirect: to.fullPath } };
  }
  if (to.meta.teacher && !auth.isTeacher) return { path: '/' };
  if (to.meta.student && auth.user?.role !== 'STUDENT') return { path: '/' };
  return true;
});

export default router;
