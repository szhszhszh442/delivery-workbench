import type { ProjectMember } from '@/api/directory'
import type { TaskScope } from '@/api/tasks'

export function memberName(members: ProjectMember[], id: string | null) {
  if (id === null) return '未分派'
  return members.find((member) => member.id === id)?.user.displayName ?? id
}

export function emptyScope(): TaskScope {
  return { title: '', goal: '', expectedOutcome: '', acceptanceCriteria: [], openQuestions: [] }
}

export function scopePayload(task: TaskScope): TaskScope {
  return {
    title: task.title.trim(),
    goal: task.goal.trim(),
    expectedOutcome: task.expectedOutcome.trim(),
    acceptanceCriteria: task.acceptanceCriteria.filter((entry) => entry.text.trim() !== '')
      .map((entry) => ({ key: entry.key, text: entry.text.trim() })),
    openQuestions: task.openQuestions.filter((entry) => entry.text.trim() !== '')
      .map((entry) => ({ key: entry.key, text: entry.text.trim() })),
  }
}
