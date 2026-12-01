import { request, writeJson } from '@/shared/api/http'

export interface InboxNotification {
  id: string
  workspaceId: string
  projectId: string
  projectName: string
  taskId: string | null
  taskTitle: string | null
  kind: string
  createdAt: string
  readAt: string | null
}

export interface NotificationPage {
  items: InboxNotification[]
  page: number
  pageSize: number
  total: number
}

const inboxPath = '/me/notifications'

export function getNotifications(page: number, unreadOnly: boolean): Promise<NotificationPage> {
  return request(`${inboxPath}?page=${page}&unreadOnly=${unreadOnly}`)
}

export function markNotificationRead(id: string): Promise<{ id: string; readAt: string }> {
  return writeJson(`${inboxPath}/${id}/read`, {}, undefined, 'PUT')
}
