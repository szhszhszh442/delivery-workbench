import { request } from '@/shared/api/http'
import type { Page } from './directory'

export type TaskStatus = 'DRAFT' | 'READY' | 'IN_PROGRESS' | 'IN_REVIEW' | 'DONE' | 'CANCELLED'
export type TaskAction = 'EDIT_SCOPE' | 'READY' | 'ASSIGN' | 'CLAIM' | 'START'
  | 'SUBMIT' | 'APPROVE' | 'RETURN' | 'WITHDRAW' | 'COMPLETE' | 'EDIT_DOCUMENT_REFERENCES' | 'ADD_CHILD' | 'EDIT_RELATIONS' | 'MANAGE_BLOCKERS'
  | 'CANCEL' | 'REOPEN' | 'RESTORE' | 'EXCLUDE_FROM_PARENT' | 'EDIT_EXECUTION_NOTES' | 'EDIT_CHECKLIST'

export interface Entry {
  key: string
  text: string
}

export interface TaskScope {
  title: string
  goal: string
  expectedOutcome: string
  acceptanceCriteria: Entry[]
  openQuestions: Entry[]
}

export interface TaskSummary {
  id: string
  title: string
  status: TaskStatus
  assigneeMemberId: string | null
  reviewerMemberId: string | null
  version: number
  parentTaskId: string | null
  parentExclusionReason: string | null
}

export interface Task extends TaskSummary, TaskScope {
  allowedActions: TaskAction[]
  executionNotes: string
  currentSubmissionId: string | null
  submissionCount: number
  cancelledFromStatus: TaskStatus | null
  terminalReason: string | null
  parentExcludedByMemberId: string | null
  parentExcludedAt: string | null
}

export interface TaskPage {
  items: TaskSummary[]
  page: number
  pageSize: number
  total: number
}

export interface OverviewBlocker {
  id: string
  taskId: string
  taskTitle: string
  taskStatus: TaskStatus
  reason: string
}

export interface ProjectTaskOverview {
  statusCounts: { status: TaskStatus; count: number }[]
  openBlockers: Page<OverviewBlocker>
}

export type TaskResponsibility = 'ASSIGNEE' | 'REVIEWER'

export interface TaskDuty {
  workspaceId: string
  projectId: string
  projectName: string
  taskId: string
  taskTitle: string
  taskStatus: TaskStatus
  currentSubmissionId: string | null
}

export const taskStatusNames: Record<TaskStatus, string> = {
  DRAFT: '待梳理',
  READY: '待开始',
  IN_PROGRESS: '进行中',
  IN_REVIEW: '待处理旧成果',
  DONE: '已完成',
  CANCELLED: '已取消',
}

export const taskStatuses = Object.keys(taskStatusNames) as TaskStatus[]

export function getTasks(path: string, page: number, filters: {
  status: TaskStatus | ''
  assigneeMemberId: string
  q: string
}, signal?: AbortSignal): Promise<TaskPage> {
  const query = new URLSearchParams({ page: String(page) })
  if (filters.status) query.set('status', filters.status)
  if (filters.assigneeMemberId) query.set('assigneeMemberId', filters.assigneeMemberId)
  if (filters.q) query.set('q', filters.q)
  return request(`${path}?${query}`, { signal })
}

export function getTaskDuties(page: number, responsibility: TaskResponsibility, status: TaskStatus, signal?: AbortSignal): Promise<Page<TaskDuty>> {
  const query = new URLSearchParams({ responsibility, status, page: String(page) })
  return request(`/me/tasks?${query}`, { signal })
}

export function getProjectTaskOverview(projectId: string, page: number, signal?: AbortSignal): Promise<ProjectTaskOverview> {
  return request(`/projects/${projectId}/tasks/overview?page=${page}&pageSize=5`, { signal })
}
