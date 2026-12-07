import { createRouter, createWebHistory } from 'vue-router'

const workbench = () => import('@/pages/workbench/WorkbenchPage.vue')

export default createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes: [
    { path: '/', redirect: { name: 'work-execution' } },
    { path: '/login', name: 'login', component: workbench },
    { path: '/my-work/execution', name: 'work-execution', component: workbench },
    { path: '/my-work/review', redirect: to => ({
      name: 'work-execution', query: { ...to.query, status: 'IN_REVIEW', page: undefined },
    }) },
    { path: '/notifications', name: 'notifications', component: workbench },
    { path: '/workspaces', name: 'workspaces', component: workbench },
    { path: '/projects', name: 'projects', component: workbench },
    { path: '/projects/:projectId', name: 'project-overview', component: workbench },
    { path: '/projects/:projectId/tasks', name: 'project-tasks', component: workbench },
    { path: '/projects/:projectId/tasks/:taskId', name: 'task-detail', component: workbench },
    { path: '/projects/:projectId/documents', name: 'project-documents', component: workbench },
    { path: '/projects/:projectId/members', name: 'project-members', component: workbench },
    { path: '/:pathMatch(.*)*', name: 'not-found', component: workbench },
  ],
})
