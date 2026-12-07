<script setup lang="ts">
import { computed, defineAsyncComponent, nextTick, onUnmounted, reactive, ref, watch } from 'vue'
import { ChevronRight } from 'lucide-vue-next'
import { useQueryClient } from '@tanstack/vue-query'
import { onBeforeRouteLeave, onBeforeRouteUpdate, useRoute, useRouter, type RouteLocationNormalized } from 'vue-router'
import WorkbenchShell from '@/app/layouts/WorkbenchShell.vue'
import WorkbenchNavigation from '@/app/layouts/WorkbenchNavigation.vue'
import type { CurrentUser } from '@/features/auth/api'
import { taskKeys } from '@/features/tasks/queryKeys'
import { projectSections } from '@/features/projects/navigation'
import ProjectsDirectory from '@/pages/projects/ProjectsDirectory.vue'
import ProjectTasks from '@/pages/project/tasks/ProjectTasks.vue'
import TaskDetail from '@/pages/task-detail/TaskDetail.vue'
import { createCommandSender } from '@/shared/api/commands'
import Disclosure from '@/shared/ui/Disclosure.vue'
import { ApiError, describeApiError, request } from '@/shared/api/http'
import DocumentPanel from './DocumentPanel.vue'
import MemberAccessActions from './MemberAccessActions.vue'
import NotificationInbox from './NotificationInbox.vue'
import ProjectOverview from './ProjectOverview.vue'
import TaskDutyQueue from './TaskDutyQueue.vue'
import type { InboxNotification } from '../api/notifications'
import { taskStatusNames, type TaskDuty, type TaskStatus } from '../api/tasks'
import ProjectStatusHistory from '@/features/projects/ProjectStatusHistory.vue'
import { projectStatusHistoryKey } from '@/features/projects/queryKeys'
import {
  list, type Workspace, type Project, type WorkspaceMember, type ProjectMember, type WorkspaceRole, type ProjectRole,
} from '../api/directory'

const AiTaskDraftPanel = defineAsyncComponent(() => import('./AiTaskDraftPanel.vue'))
const route = useRoute()
const router = useRouter()
const cache = useQueryClient()
const props = defineProps<{ user: CurrentUser; signingOut: boolean; logoutError: string }>()
const emit = defineEmits<{ logout: []; sessionExpired: [] }>()

const workspaces = ref<Workspace[]>([])
const workspace = ref<Workspace>()
const projects = ref<Project[]>([])
const workspaceLoading = ref(true)
const workspaceStorageKey = `workbench:workspace:${props.user.id}`
const project = ref<Project>()
const workspaceMembers = ref<WorkspaceMember[]>([])
const projectMembers = ref<ProjectMember[]>([])
const notificationInbox = ref<InstanceType<typeof NotificationInbox>>()
const aiDraftsOpen = ref(false)
const canOpenAiDrafts = computed(() => {
  const current = project.value
  return current && (current.currentRole !== 'OBSERVER'
    || Boolean(sessionStorage.getItem(`workbench:task-draft:${props.user.id}:${current.id}`)))
})

const workspaceName = ref('')
const projectStatusReason = ref('')
const openProjectTasks = ref<{ objectId: string; title: string; status: TaskStatus }[]>([])
const hasMoreActiveTasks = ref(false)
const memberLogin = ref('')
const workspaceRole = ref<WorkspaceRole>('MEMBER')
const projectMemberId = ref('')
const projectRole = ref<ProjectRole>('CONTRIBUTOR')
const busy = ref(false)
const error = ref('')
const command = createCommandSender()

const roleNames = {
  ADMIN: '空间管理员',
  MEMBER: '空间成员',
  OWNER: '项目管理员',
  CONTRIBUTOR: '项目成员',
  OBSERVER: '仅查看',
}
const candidates = computed(() =>
  workspaceMembers.value.filter((member) =>
    member.status === 'ACTIVE' && !projectMembers.value.some(
      (projectMember) => projectMember.workspaceMemberId === member.id && projectMember.effective,
    ),
  ),
)

async function run(operation: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    await operation()
  } catch (failure) {
    if (failure instanceof ApiError && failure.status === 401) {
      emit('sessionExpired')
      return
    }
    error.value = describeApiError(failure)
  } finally {
    busy.value = false
  }
}

function resourceId(raw: unknown) {
  return typeof raw === 'string' && /^[1-9][0-9]{0,18}$/.test(raw) ? raw : undefined
}

function routeTask(location: RouteLocationNormalized) {
  return resourceId(location.name === 'task-detail' ? location.params.taskId : location.query.task)
}

function routeProject(location: RouteLocationNormalized) {
  return resourceId(location.params.projectId) ?? (routeTask(location) ? resourceId(location.query.project) : undefined)
}

const fullPage = computed(() => route.name === 'task-detail')
const taskReturnLabel = computed(() => fullPage.value || route.name === 'project-tasks' ? '返回看板' : '返回列表')
const currentSection = computed(() => projectSections.find((section) => section.name === route.name))
const projectPage = computed(() => Boolean(currentSection.value))
const taskId = computed(() => routeTask(route))
const projectId = computed(() => routeProject(route))
const detailSection = computed(() => typeof route.query.section === 'string' ? route.query.section : undefined)
const submissionId = computed(() => resourceId(route.query.submission))
const hasDetail = computed(() => fullPage.value || Boolean(taskId.value))
const projectLoading = ref(false)
const projectError = ref('')
const drafts = reactive(new Set<string>())
const boardDraft = ref(false)
const documentDraft = ref(false)
const hasUnsavedDraft = computed(() => drafts.size > 0 || boardDraft.value || documentDraft.value)
const relatedTasks = ref<{ id: string; section?: string; submission?: string }[]>([])
let workspaceRead = 0
let projectRead = 0

function reportError(failure: unknown) {
  if (failure instanceof ApiError && failure.status === 401) emit('sessionExpired')
  else error.value = describeApiError(failure)
}

async function refreshWorkspaces(preferredId?: string) {
  workspaceLoading.value = true
  try {
    workspaces.value = await list<Workspace>('/workspaces')
    const desired = preferredId ?? workspace.value?.id ?? sessionStorage.getItem(workspaceStorageKey)
    await selectWorkspace(workspaces.value.find((item) => item.id === desired) ?? workspaces.value[0])
  } finally {
    workspaceLoading.value = false
  }
}

async function selectWorkspace(item?: Workspace) {
  const read = ++workspaceRead
  if (workspace.value?.id !== item?.id) {
    projects.value = []
    workspaceMembers.value = []
  }
  workspace.value = item
  if (!item) {
    workspaceLoading.value = false
    sessionStorage.removeItem(workspaceStorageKey)
    return
  }
  workspaceLoading.value = true
  sessionStorage.setItem(workspaceStorageKey, item.id)
  try {
    const [availableProjects, members] = await Promise.all([
      list<Project>(`/workspaces/${item.id}/projects`),
      list<WorkspaceMember>(`/workspaces/${item.id}/members`),
    ])
    if (read === workspaceRead) {
      projects.value = availableProjects
      workspaceMembers.value = members
    }
  } finally {
    if (read === workspaceRead) workspaceLoading.value = false
  }
}

const ready = refreshWorkspaces().catch(reportError)

function chooseWorkspace(id: string) {
  const next = workspaces.value.find((item) => item.id === id)
  if (!next) return
  return run(async () => {
    if (route.params.projectId) {
      const failure = await router.push({ name: 'projects' })
      if (failure) return
    }
    await selectWorkspace(next)
  })
}

function resetProjectStatusForm() {
  projectStatusReason.value = ''
  openProjectTasks.value = []
  hasMoreActiveTasks.value = false
}

function clearProjectQueries(ids: string[]) {
  for (const id of ids) {
    for (const queryKey of [taskKeys.project(props.user.id, id), projectStatusHistoryKey(props.user.id, id)]) {
      void cache.cancelQueries({ queryKey })
      cache.removeQueries({ queryKey })
    }
    notificationInbox.value?.projectUnavailable(id)
  }
  void cache.invalidateQueries({ queryKey: taskKeys.duties(props.user.id) })
}

function clearProjectAccess(id: string) {
  project.value = undefined
  projectMembers.value = []
  aiDraftsOpen.value = false
  projectMemberId.value = ''
  projectRole.value = 'CONTRIBUTOR'
  drafts.clear()
  boardDraft.value = false
  documentDraft.value = false
  resetProjectStatusForm()
  projects.value = projects.value.filter(item => item.id !== id)
  clearProjectQueries([id])
}

async function loadProject(id = projectId.value) {
  const read = ++projectRead
  if (project.value?.id !== id) {
    project.value = undefined
    projectMembers.value = []
    aiDraftsOpen.value = false
    projectMemberId.value = ''
    projectRole.value = 'CONTRIBUTOR'
    resetProjectStatusForm()
  }
  projectLoading.value = Boolean(id)
  projectError.value = ''
  if (!id) return
  try {
    const [details, members] = await Promise.all([
      request<Project>(`/projects/${id}`),
      list<ProjectMember>(`/projects/${id}/members`).then(
        items => ({ items }),
        (failure: unknown) => {
          if (failure instanceof ApiError && [401, 403, 404].includes(failure.status)) throw failure
          return { failure }
        },
      ),
    ])
    if (read !== projectRead) return
    await ready
    if (read !== projectRead) return
    if (details.workspaceId !== workspace.value?.id && (projectPage.value || fullPage.value)) {
      const next = workspaces.value.find((item) => item.id === details.workspaceId)
      if (next) await selectWorkspace(next).catch(reportError)
    }
    if (read !== projectRead) return
    if (project.value && project.value.status !== details.status) resetProjectStatusForm()
    project.value = details
    projects.value = projects.value.map(item => item.id === details.id ? details : item)
    if ('failure' in members) projectError.value = describeApiError(members.failure)
    else projectMembers.value = members.items
  } catch (failure) {
    if (read !== projectRead) return
    if (failure instanceof ApiError && failure.status === 401) {
      emit('sessionExpired')
      return
    }
    if (failure instanceof ApiError && [403, 404].includes(failure.status)) clearProjectAccess(id)
    projectError.value = describeApiError(failure)
  } finally {
    if (read === projectRead) projectLoading.value = false
  }
}

function refreshTaskViews(id = projectId.value) {
  if (id) void cache.invalidateQueries({ queryKey: taskKeys.project(props.user.id, id) })
  void cache.invalidateQueries({ queryKey: taskKeys.duties(props.user.id) })
}

watch(projectId, (id) => { void loadProject(id) }, { immediate: true })
watch(taskId, (id, previous) => {
  if (id || !previous) return
  drafts.clear()
  relatedTasks.value = []
  void nextTick(() => {
    const source = document.querySelector<HTMLElement>(`[data-task-trigger="${CSS.escape(previous)}"]`)
    source?.focus({ preventScroll: true })
    if (!source || document.activeElement !== source) document.getElementById('work-content')?.focus({ preventScroll: true })
  })
})

function confirmLeave(to: RouteLocationNormalized, from: RouteLocationNormalized) {
  if (to.name === 'login') return true
  const sameProject = routeProject(to) === routeProject(from)
  const leavingDetail = routeTask(from) && drafts.size > 0 && (!routeTask(to) || !sameProject)
  const leavingBoard = from.name === 'project-tasks' && (to.name !== 'project-tasks' || !sameProject)
  if (leavingBoard && boardDraft.value) {
    return window.confirm(leavingDetail
      ? '看板和任务详情都有未保存的草稿。离开并放弃草稿？'
      : '有未保存的新建任务草稿。离开看板并放弃草稿？')
  }
  const leavingDocuments = from.name === 'project-documents' && (to.name !== 'project-documents' || !sameProject)
  if (leavingDocuments && documentDraft.value) {
    return window.confirm(leavingDetail
      ? '文档和任务详情都有未保存的草稿。离开并放弃草稿？'
      : '有未保存的文档草稿。离开文档页并放弃草稿？')
  }
  return !leavingDetail || window.confirm('有未保存的任务草稿。离开详情并放弃草稿？')
}
onBeforeRouteUpdate(confirmLeave)
onBeforeRouteLeave(confirmLeave)

function confirmUnload(event: BeforeUnloadEvent) {
  event.preventDefault()
  event.returnValue = ''
}

watch(hasUnsavedDraft, (dirty) => {
  if (dirty) window.addEventListener('beforeunload', confirmUnload)
  else window.removeEventListener('beforeunload', confirmUnload)
}, { immediate: true })
onUnmounted(() => window.removeEventListener('beforeunload', confirmUnload))

function markDraft(id: string, dirty: boolean) {
  if (dirty) drafts.add(id)
  else drafts.delete(id)
}

function detailLocation(id: string, targetProject: string, section?: string, submission?: string) {
  const query = { ...route.query, section, submission }
  if (fullPage.value) return { name: 'task-detail', params: { projectId: targetProject, taskId: id }, query }
  return {
    name: route.name,
    params: route.params,
    query: { ...query, task: id, project: route.params.projectId ? undefined : targetProject },
  }
}

function openTask(id: string, targetProject: string, section?: string, submission?: string) {
  const location = detailLocation(id, targetProject, section, submission)
  if (taskId.value && projectId.value === targetProject) {
    if (id !== taskId.value) relatedTasks.value.push({ id: taskId.value, section: detailSection.value, submission: submissionId.value })
    return router.replace(location)
  }
  return router.push({ ...location, state: { workbenchDetail: true } })
}

function openProjectTask(id: string, section?: string) {
  if (project.value) void openTask(id, project.value.id, section)
}

function openNotificationTask({ projectId: targetProject, taskId: id }: InboxNotification) {
  if (id) void openTask(id, targetProject)
}

function openDutyTask(item: TaskDuty) {
  void openTask(item.taskId, item.projectId, item.currentSubmissionId ? 'submissions' : undefined,
    item.currentSubmissionId ?? undefined)
}

function locate(section: string, submission?: string) {
  if (taskId.value && projectId.value) {
    void router.replace(detailLocation(taskId.value, projectId.value, section === 'overview' ? undefined : section, submission))
  }
}

function returnToTask() {
  const previous = relatedTasks.value.pop()
  if (previous && projectId.value) {
    void router.replace(detailLocation(previous.id, projectId.value, previous.section, previous.submission))
  }
}

function closeTask() {
  if (fullPage.value) {
    void router.push(projectId.value ? { name: 'project-tasks', params: { projectId: projectId.value } } : { name: 'work-execution' })
  } else if (window.history.state?.workbenchDetail === true) {
    router.back()
  } else {
    const { task, project: detailProject, section, submission, ...query } = route.query
    void router.replace({ name: route.name, params: route.params, query })
  }
}

const taskLink = computed(() => {
  if (!projectId.value || !taskId.value) return ''
  const { href } = router.resolve({
    name: 'task-detail', params: { projectId: projectId.value, taskId: taskId.value },
    query: { section: detailSection.value, submission: submissionId.value },
  })
  return new URL(href, window.location.origin).href
})

function changeProjectStatus(current: Project) {
  return run(async () => {
    const action = current.status === 'ACTIVE' ? 'archive' : 'restore'
    const reason = projectStatusReason.value.trim()
    openProjectTasks.value = []
    hasMoreActiveTasks.value = false
    try {
      const result = await command<Project>(`/projects/${current.id}/${action}`, {
        expectedVersion: current.version, reason,
      })
      function applyStatus(item: Project): Project {
        if (item.id !== result.id || item.version >= result.version) return item
        return { ...item, status: result.status, version: result.version }
      }
      projects.value = projects.value.map(applyStatus)
      refreshTaskViews(result.id)
      if (projectId.value !== result.id) return
      if (project.value) project.value = applyStatus(project.value)
      resetProjectStatusForm()
      await loadProject(result.id)
    } catch (failure) {
      if (failure instanceof ApiError && projectId.value === current.id) {
        const violations = failure.details?.violations
        if (Array.isArray(violations)) {
          openProjectTasks.value = violations.filter(item => item?.reason === 'TASK_ACTIVE')
          hasMoreActiveTasks.value = failure.details?.hasMoreActiveTasks === true
        }
        if ([403, 404, 409].includes(failure.status)) {
          await loadProject(current.id)
        }
      }
      throw failure
    }
  })
}

function replaceMember<T extends ProjectMember | WorkspaceMember>(members: T[], updated: T) {
  return members.map(member => member.id === updated.id && member.version < updated.version ? updated : member)
}

function confirmedSelfRemoval(updated: ProjectMember | WorkspaceMember, members: (ProjectMember | WorkspaceMember)[]) {
  return updated.user.id === props.user.id && updated.status === 'INACTIVE'
    && members.some(member => member.id === updated.id && member.version <= updated.version)
}

async function returnToProjectDirectory() {
  await router.replace({ name: 'projects' })
  await nextTick()
  document.getElementById('work-content')?.focus({ preventScroll: true })
}

async function finishLeavingProject(id: string) {
  const workspaceId = workspace.value?.id
  projectRead++
  projectLoading.value = false
  clearProjectAccess(id)
  await returnToProjectDirectory()
  await run(() => refreshWorkspaces(workspaceId))
}

async function finishLeavingWorkspace(id: string) {
  clearProjectQueries(projects.value.filter(project => project.workspaceId === id).map(project => project.id))
  workspaces.value = workspaces.value.filter(item => item.id !== id)
  const selection = selectWorkspace(workspaces.value[0]).catch(reportError)
  await returnToProjectDirectory()
  await selection
}

function refreshMemberships(updated?: ProjectMember | WorkspaceMember) {
  const workspaceId = workspace.value?.id
  const currentProjectId = project.value?.id
  if (updated && 'workspaceMemberId' in updated) {
    if (currentProjectId && currentProjectId === projectId.value && confirmedSelfRemoval(updated, projectMembers.value)) {
      return finishLeavingProject(currentProjectId)
    }
    projectMembers.value = replaceMember(projectMembers.value, updated)
  } else if (updated) {
    if (workspaceId && confirmedSelfRemoval(updated, workspaceMembers.value)) return finishLeavingWorkspace(workspaceId)
    workspaceMembers.value = replaceMember(workspaceMembers.value, updated)
  }
  return run(async () => {
    if (currentProjectId) await loadProject(currentProjectId)
    await refreshWorkspaces(workspaceId)
  })
}
function createWorkspace() {
  return run(async () => {
    const created = await command<Workspace>('/workspaces', { name: workspaceName.value.trim() })
    workspaceName.value = ''
    await refreshWorkspaces(created.id)
  })
}

function createProject(name: string, goal: string) {
  const workspaceId = workspace.value?.id
  if (!workspaceId) return
  return run(async () => {
    const path = `/workspaces/${workspaceId}/projects`
    const created = await command<Project>(path, { name, goal })
    projects.value = [created, ...projects.value]
    await router.push({ name: 'project-overview', params: { projectId: created.id } })
  })
}

function addWorkspaceMember(workspaceId: string) {
  return run(async () => {
    const path = `/workspaces/${workspaceId}/members`
    await command<WorkspaceMember>(path, {
      loginName: memberLogin.value.trim().toLowerCase(),
      role: workspaceRole.value,
    })
    memberLogin.value = ''
    workspaceMembers.value = await list<WorkspaceMember>(path)
  })
}

function addProjectMember(projectId: string) {
  return run(async () => {
    const path = `/projects/${projectId}/members`
    await command<ProjectMember>(path, { workspaceMemberId: projectMemberId.value, role: projectRole.value })
    projectMemberId.value = ''
    projectRole.value = 'CONTRIBUTOR'
    projectMembers.value = await list<ProjectMember>(path)
  })
}
</script>

<template>
  <WorkbenchShell :has-detail="hasDetail">
    <template #navigation>
      <WorkbenchNavigation :user-name="user.displayName" :workspaces="workspaces" :workspace="workspace"
        :projects="projects" :signing-out="signingOut"
        @select-workspace="chooseWorkspace" @logout="emit('logout')" />
    </template>

    <p v-if="error || logoutError" role="alert">{{ error || logoutError }}</p>
    <p v-if="busy" role="status">正在处理…</p>

    <TaskDutyQueue v-if="route.name === 'work-review' || route.name === 'work-execution'" :key="route.name"
      :responsibility="route.name === 'work-review' ? 'REVIEWER' : 'ASSIGNEE'" :user-id="user.id" :selected-id="taskId"
      @open-task="openDutyTask" @session-expired="emit('sessionExpired')" />
    <NotificationInbox v-else-if="route.name === 'notifications'" ref="notificationInbox" :disabled="busy"
      @open-task="openNotificationTask" @session-expired="emit('sessionExpired')" />

    <ProjectsDirectory v-else-if="route.name === 'projects'" :workspace="workspace" :projects="projects"
      :loading="workspaceLoading" :saving="busy" @create="createProject" />

    <div v-else-if="route.name === 'workspaces'" class="manage">
      <h1>空间设置</h1>
      <section class="panel">
        <form @submit.prevent="createWorkspace">
          <label>空间名称 <input v-model="workspaceName" required maxlength="120"></label>
          <button data-variant="primary" :disabled="busy">创建空间</button>
        </form>
      </section>
      <section v-if="workspace" class="panel">
          <h2>{{ workspace.name }}</h2>
          <p>{{ roleNames[workspace.currentRole] }}</p>

          <h3>空间成员</h3>
          <ul>
            <li v-for="member in workspaceMembers" :key="member.id">
              {{ member.user.displayName }}（{{ member.user.loginName }}） · {{ roleNames[member.role] }}
              <span v-if="member.status === 'INACTIVE'"> · 已失效</span>
              <MemberAccessActions
                :key="member.version"
                scope="workspace"
                :scope-id="workspace.id"
                :user-id="user.id"
                :visible-projects="projects"
                :member="member"
                :manager="workspace.currentRole === 'ADMIN'"
                :self="member.user.id === user.id"
                @changed="refreshMemberships"
                @session-expired="emit('sessionExpired')"
              />
            </li>
          </ul>
          <form v-if="workspace.currentRole === 'ADMIN'" @submit.prevent="addWorkspaceMember(workspace.id)">
            <label>已有账号 <input v-model="memberLogin" required maxlength="64"></label>
            <label>空间角色
              <select v-model="workspaceRole">
                <option value="MEMBER">空间成员</option>
                <option value="ADMIN">空间管理员</option>
              </select>
            </label>
            <button :disabled="busy">添加到空间</button>
          </form>
      </section>
    </div>

    <div v-else-if="projectPage" class="project">
      <div v-if="projectError" class="page-error">
        <p role="alert">{{ projectError }}</p>
        <button type="button" @click="loadProject()">重试读取</button>
      </div>
      <header v-if="project" class="project-header">
        <nav class="project-path" aria-label="项目路径">
          <RouterLink :to="{ name: 'projects' }">项目</RouterLink>
          <template v-if="route.name !== 'project-overview'">
            <ChevronRight :size="13" aria-hidden="true" />
            <RouterLink :to="{ name: 'project-overview', params: { projectId: project.id } }">{{ project.name }}</RouterLink>
          </template>
        </nav>
        <div class="project-heading">
          <h1>
            <span v-if="route.name === 'project-overview'">{{ project.name }}</span>
            <template v-else>
              <span class="section-title">{{ currentSection?.label }}</span>
              <span class="compact-project-title">{{ project.name }}</span>
            </template>
          </h1>
          <span v-if="project.status === 'ARCHIVED'" class="role">已归档</span>
        </div>
        <p v-if="route.name === 'project-overview'" class="goal">{{ project.goal }}</p>
        <nav aria-label="项目导航" class="project-nav">
          <RouterLink v-for="section in projectSections" :key="section.name" :to="{ name: section.name, params: { projectId: project.id } }">
            {{ section.label }}
          </RouterLink>
        </nav>
      </header>
      <div v-if="project" :key="project.id" class="project-content">
        <section v-if="route.name === 'project-overview'" class="panel">
          <ProjectOverview :project-id="project.id" :user-id="user.id" :checking-project="projectLoading"
            @open-blockers="openProjectTask($event, 'blockers')" @check-project="loadProject()"
            @session-expired="emit('sessionExpired')" />
          <ProjectStatusHistory :project-id="project.id" :version="project.version" :user-id="user.id"
            @check-access="loadProject()" @session-expired="emit('sessionExpired')" />
          <Disclosure v-if="project.currentRole === 'OWNER'" class="project-settings" title="项目设置">
            <form @submit.prevent="changeProjectStatus(project)">
              <label>{{ project.status === 'ACTIVE' ? '归档原因' : '恢复项目原因' }}
                <input v-model="projectStatusReason" required maxlength="500">
              </label>
              <button :disabled="busy || !projectStatusReason.trim()">
                {{ project.status === 'ACTIVE' ? '归档项目' : '恢复项目' }}
              </button>
              <template v-if="project.status === 'ACTIVE' && openProjectTasks.length">
                <div v-if="hasMoreActiveTasks">
                  <p>还有其他未完成任务。当前显示前 {{ openProjectTasks.length }} 项。</p>
                  <RouterLink :to="{ name: 'project-tasks', params: { projectId: project.id } }">打开任务看板</RouterLink>
                </div>
                <ul>
                  <li v-for="task in openProjectTasks" :key="task.objectId">
                    <button type="button" @click="openProjectTask(task.objectId)">{{ task.title }}</button>
                    · {{ taskStatusNames[task.status] }}
                  </li>
                </ul>
              </template>
            </form>
          </Disclosure>
        </section>
        <section v-else-if="route.name === 'project-tasks'">
          <ProjectTasks :project="project" :members="projectMembers" :user-id="user.id" :selected-id="taskId"
            :checking-project="projectLoading" @open-task="openProjectTask" @changed="refreshTaskViews" @check-project="loadProject()"
            @draft-change="boardDraft = $event" @session-expired="emit('sessionExpired')">
            <template v-if="canOpenAiDrafts" #actions>
              <button type="button" data-variant="quiet" class="draft-toggle" aria-label="AI 任务草案"
                :aria-expanded="aiDraftsOpen" @click="aiDraftsOpen = !aiDraftsOpen">
                AI<span class="draft-full-label"> 任务</span>草案
              </button>
            </template>
            <template v-if="canOpenAiDrafts && aiDraftsOpen" #beforeTasks>
              <AiTaskDraftPanel class="project-ai" :project-id="project.id" :user-id="user.id"
                :can-write="project.status === 'ACTIVE' && project.currentRole !== 'OBSERVER'"
                @open-task="openProjectTask" @adopted="refreshTaskViews" @check-access="loadProject()"
                @session-expired="emit('sessionExpired')" />
            </template>
          </ProjectTasks>
        </section>
        <DocumentPanel v-else-if="route.name === 'project-documents'" :project="project" :members="projectMembers"
          @open-task="openProjectTask" @check-access="loadProject()" @session-expired="emit('sessionExpired')"
          @draft-change="documentDraft = $event" />
        <section v-else class="panel">
          <ul>
            <li v-for="member in projectMembers" :key="member.id">
              {{ member.user.displayName }} · {{ roleNames[member.role] }}
              <span v-if="!member.effective"> · 已失效</span>
              <MemberAccessActions
                :key="member.version"
                scope="project"
                :scope-id="project.id"
                :user-id="user.id"
                :member="member"
                :manager="project.currentRole === 'OWNER'"
                :self="member.user.id === user.id"
                @changed="refreshMemberships"
                @check-access="loadProject()"
                @session-expired="emit('sessionExpired')"
                @focus-task="openProjectTask($event)"
              />
            </li>
          </ul>
          <form
            v-if="project.currentRole === 'OWNER' && project.status === 'ACTIVE'"
            @submit.prevent="addProjectMember(project.id)"
          >
            <label>从空间成员中选择
              <select v-model="projectMemberId" required>
                <option disabled value="">请选择成员</option>
                <option v-for="member in candidates" :key="member.id" :value="member.id">
                  {{ member.user.displayName }}（{{ member.user.loginName }}）
                </option>
              </select>
            </label>
            <label>项目角色
              <select v-model="projectRole" aria-describedby="project-role-help">
                <option value="CONTRIBUTOR">项目成员</option>
                <option value="OBSERVER">仅查看</option>
                <option value="OWNER">项目管理员</option>
              </select>
            </label>
            <p id="project-role-help">仅查看成员可以查看项目，不能编辑或评论。</p>
            <button :disabled="busy || !candidates.length">添加到项目</button>
          </form>
        </section>
      </div>
      <div v-else-if="projectLoading" class="skeleton" aria-busy="true"></div>
      <p v-else-if="!projectId" role="alert">无法访问此内容</p>
    </div>
    <p v-else-if="route.name === 'not-found'" role="alert">无法访问此页面</p>

    <template #detail>
      <KeepAlive :max="8">
        <TaskDetail v-if="project && taskId && project.id === projectId" :key="`${project.id}:${taskId}`"
          :project="project" :members="projectMembers" :user-id="user.id" :task-id="taskId" :section="detailSection"
          :submission-id="submissionId" :full-page="fullPage" :can-return-to-task="relatedTasks.length > 0" :share-url="taskLink"
          :return-label="taskReturnLabel"
          @open-task="openProjectTask" @close="closeTask" @return-to-task="returnToTask"
          @locate="locate" @draft-change="markDraft" @changed="refreshTaskViews" @check-access="loadProject()"
          @session-expired="emit('sessionExpired')" />
      </KeepAlive>
      <div v-if="!project || !taskId" class="detail-fallback">
        <button type="button" @click="closeTask">{{ taskReturnLabel }}</button>
        <div v-if="projectLoading" class="skeleton" aria-busy="true"></div>
        <p v-else role="alert">{{ projectError || '无法访问此内容' }}</p>
      </div>
    </template>
  </WorkbenchShell>
</template>

<style scoped>
h1 { margin: 0 0 var(--space-2); font-size: 1.5rem; }
h2 { font-size: 1.125rem; }
.project-header { margin-bottom: var(--space-4); }
.project-path { display: flex; align-items: center; gap: var(--space-1); min-height: 2rem; margin-bottom: var(--space-2); color: var(--color-text-muted); }
.project-path a { min-width: 0; overflow-wrap: anywhere; color: var(--color-text-muted); text-decoration: none; }
.project-path a:hover { color: var(--color-accent); text-decoration: underline; }
.project-path :deep(svg) { flex: none; }
.compact-project-title { display: none; }
.project-content { min-width: 0; border: 1px solid var(--color-divider); border-radius: var(--radius-overlay); padding: var(--space-4); background: var(--color-surface); }
.project-heading { display: flex; align-items: baseline; flex-wrap: wrap; gap: var(--space-1) var(--space-3); }
.project-heading h1 { margin: 0; overflow-wrap: anywhere; }
.goal { white-space: pre-wrap; overflow-wrap: anywhere; margin: var(--space-2) 0; max-width: 70ch; }
.role, .goal { color: var(--color-text-muted); }
.role { font-size: 0.8125rem; }
.project-nav {
  display: none;
  flex-wrap: wrap;
  gap: var(--space-3);
  margin-top: var(--space-3);
  border-bottom: 1px solid var(--color-divider);
}
.project-nav a {
  display: inline-flex;
  align-items: center;
  padding: var(--space-2);
  color: var(--color-text-muted);
  text-decoration: none;
  border-bottom: 2px solid transparent;
}
.project-nav a:hover { color: var(--color-accent); }
.project-nav a.router-link-active { color: var(--color-accent); border-bottom-color: var(--color-accent); font-weight: 600; }
.project-ai { margin-bottom: var(--space-3); }
.draft-toggle { gap: 0; color: var(--color-accent); white-space: nowrap; }
.project-settings { margin-top: var(--space-5); border-top: 1px solid var(--color-divider); }
.panel, .page-error { padding-block: var(--space-2); }
form, label { display: grid; gap: var(--space-2); }
form { max-width: 32rem; margin: var(--space-3) 0 var(--space-5); }
form button { justify-self: start; }
.detail-fallback { padding: var(--space-5); }
@media (max-width: 1023px) {
  .project-nav { display: flex; }
  .project-path, .section-title { display: none; }
  .compact-project-title { display: inline; }
}
@media (max-width: 767px) {
  .project-header { margin-bottom: var(--space-3); }
  .project-path { margin-bottom: var(--space-1); }
  .project-content { padding: var(--space-2); }
  .project-nav { margin-top: var(--space-2); }
  .project-nav a { min-height: 2.75rem; }
  .draft-toggle { padding-inline: var(--space-2); }
  .draft-full-label { display: none; }
}
</style>
