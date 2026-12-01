import { Files, LayoutDashboard, ListTodo, UsersRound } from 'lucide-vue-next'

export const projectSections = [
  { name: 'project-overview', label: '概览', icon: LayoutDashboard },
  { name: 'project-tasks', label: '任务', icon: ListTodo },
  { name: 'project-documents', label: '文档', icon: Files },
  { name: 'project-members', label: '成员', icon: UsersRound },
] as const
