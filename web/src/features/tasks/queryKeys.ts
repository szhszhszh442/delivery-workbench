export const taskKeys = {
  project: (userId: string, projectId: string) => ['tasks', userId, projectId] as const,
  detail: (userId: string, projectId: string, taskId: string) => ['tasks', userId, projectId, 'detail', taskId] as const,
  checklist: (userId: string, projectId: string, taskId: string) => ['tasks', userId, projectId, 'checklist', taskId] as const,
  duties: (userId: string) => ['task-duties', userId] as const,
}
