export function projectStatusHistoryKey(userId: string, projectId: string) {
  return ['project-status-history', userId, projectId] as const
}
