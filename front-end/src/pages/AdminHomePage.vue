<script setup lang="ts">
const groups = [
  {
    title: '题库',
    icon: 'M4 4h13a2 2 0 0 1 2 2v14H6a2 2 0 0 1-2-2V4Zm0 14a2 2 0 0 1 2-2h13M8 8h7M8 11h4',
    links: [
      { to: '/admin/problems', label: '题目管理', description: '编辑题目、维护评测数据或恢复归档' },
      { to: '/admin/problem-generations/new', label: 'AI 自动出题', description: '创建出题任务，查看进度并审核题目' },
      { to: '/admin/problem-tags', label: '知识点管理', description: '维护知识点分类和标签' }
    ]
  },
  {
    title: '竞赛',
    icon: 'M7 4h10v5a5 5 0 0 1-10 0V4ZM7 6H3q0 6 5 6m9-6h4q0 6-5 6m-4 2v6m-4 0h8',
    links: [
      { to: '/admin/contests', label: '竞赛管理', description: '编排赛题、发布竞赛或查看榜单' },
      { to: '/admin/contests/new', label: '新建竞赛', description: '设置赛程和比赛规则' }
    ]
  },
  {
    title: '解题教练',
    icon: 'M5 4h14a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2h-9l-6 3v-3a2 2 0 0 1-1-2V6a2 2 0 0 1 2-2ZM7 9h10M7 13h6',
    links: [
      { to: '/admin/coach/assignments', label: '作业辅导限制', description: '登记作业，设置或撤销辅导限制' },
      { to: '/admin/coach/evaluations', label: '教练盲评', description: '对比两份辅导回答，记录评审意见' }
    ]
  }
];
</script>

<template>
  <div class="page-stack">
    <header class="admin-page-header">
      <h1>管理后台</h1>
      <RouterLink to="/admin/problems/new" class="button button-primary">新建题目</RouterLink>
    </header>
    <div class="admin-directory">
      <nav v-for="group in groups" :key="group.title" :aria-label="group.title">
        <h2>
          <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor"
               stroke-width="1.7" stroke-linejoin="round" stroke-linecap="round" aria-hidden="true">
            <path :d="group.icon" />
          </svg>
          {{ group.title }}
        </h2>
        <RouterLink v-for="link in group.links" :key="link.to" :to="link.to">
          <strong>{{ link.label }}</strong>
          <span>{{ link.description }}</span>
        </RouterLink>
      </nav>
    </div>
  </div>
</template>

<style scoped>
.admin-directory {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  align-items: start;
  gap: 20px;
}
nav {
  background: var(--surface-0);
  border: 1px solid var(--border);
  border-radius: 14px;
  overflow: hidden;
}
h2 {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 0;
  padding: 18px 20px;
  font-size: 1.1rem;
  background: var(--surface-1);
}
svg { color: var(--accent-hover); }
nav a {
  display: grid;
  grid-template-columns: 1fr auto;
  gap: 6px 12px;
  padding: 20px;
  border-top: 1px solid var(--border);
  color: var(--text-primary);
}
nav a::after {
  content: '→';
  grid-area: 1 / 2 / 3;
  align-self: center;
  color: var(--accent-hover);
  font-size: 1.2rem;
}
nav a:hover, nav a:focus-visible {
  background: var(--accent-soft);
  color: var(--accent-hover);
  outline-offset: -3px;
}
nav span { color: var(--text-secondary); font-size: .875rem; line-height: 1.6; }
@media (max-width: 900px) {
  .admin-directory { grid-template-columns: 1fr; gap: 16px; }
  nav a, h2 { padding: 14px 16px; }
}
</style>
