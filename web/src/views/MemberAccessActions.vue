<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { useQuery } from '@tanstack/vue-query'
import { taskKeys } from '@/features/tasks/queryKeys'
import { ApiError, describeApiError, request } from '@/shared/api/http'
import { createCommandSender } from '@/shared/api/commands'
import type { Project, ProjectMember, ProjectRole, WorkspaceMember, WorkspaceRole } from '../api/directory'
import { taskStatusNames, type TaskStatus } from '../api/tasks'

interface Responsibilities {
  lastEffectiveOwner: boolean
  items: { taskId: string; title: string; status: TaskStatus; assignee: boolean; reviewer: boolean }[]
}

const props = defineProps<{
  scope: 'project' | 'workspace'
  scopeId: string
  userId: string
  member: ProjectMember | WorkspaceMember
  visibleProjects?: Pick<Project, 'id' | 'name'>[]
  manager: boolean
  self: boolean
}>()
const emit = defineEmits<{
  changed: [member?: ProjectMember | WorkspaceMember]
  sessionExpired: []
  focusTask: [id: string]
  checkAccess: []
}>()
const roles = computed(() => props.scope === 'project'
  ? [{ id: 'OWNER', label: '项目管理员' }, { id: 'CONTRIBUTOR', label: '项目成员' }, { id: 'OBSERVER', label: '仅查看' }]
  : [{ id: 'ADMIN', label: '空间管理员' }, { id: 'MEMBER', label: '空间成员' }])
const memberPath = computed(() => `/${props.scope}s/${props.scopeId}/members/${props.member.id}`)
const canChangeRole = computed(() => props.manager && props.member.status === 'ACTIVE')
const canRemove = computed(() => (props.manager || props.self) && props.member.status === 'ACTIVE')
const canViewDuties = computed(() => props.scope === 'project' && (props.manager || props.self))
const open = ref(false)
const busy = ref(false)
const error = ref('')
const stale = ref(false)
const affectedProjects = ref<string[]>([])
const affectedProjectEntries = computed(() => {
  const names = new Map(props.visibleProjects?.map(project => [project.id, project.name]))
  return affectedProjects.value.map(id => ({ id, name: names.get(id) }))
})
const blockedRemoval = ref(false)
const dutiesHeading = ref<HTMLElement>()
const role = ref<ProjectRole | WorkspaceRole>(props.member.role)
const roleReason = ref('')
const removalReason = ref('')
const mode = ref<'REQUIRE_CLEAR' | 'REVOKE_NOW'>('REQUIRE_CLEAR')
const command = createCommandSender()
const { data: dutyData, error: dutyError, isFetching: dutyLoading, dataUpdatedAt, refetch: readDuties } = useQuery(computed(() => {
  const path = `${memberPath.value}/responsibilities`
  return {
    queryKey: [...taskKeys.project(props.userId, props.scopeId), 'member-responsibilities', props.scope, props.member.id],
    enabled: open.value && canViewDuties.value,
    queryFn: ({ signal }: { signal: AbortSignal }) => request<Responsibilities>(path, { signal }),
  }
}))
const unreadableDuties = computed(() => dutyError.value instanceof ApiError && [401, 403, 404].includes(dutyError.value.status))
const duties = computed(() => canViewDuties.value && !unreadableDuties.value ? dutyData.value : undefined)
const working = computed(() => busy.value || dutyLoading.value)

watch(dutyError, (failure) => {
  if (!(failure instanceof ApiError)) return
  if (failure.status === 401) emit('sessionExpired')
  if (failure.status === 403 || failure.status === 404) emit('checkAccess')
})

watch(dataUpdatedAt, () => {
  if (blockedRemoval.value && duties.value?.items.length === 0) {
    error.value = ''
    blockedRemoval.value = false
  }
})

async function retryDuties(event: MouseEvent) {
  const hadFocus = document.activeElement === event.currentTarget
  const result = await readDuties()
  await nextTick()
  if (hadFocus && !result.isError && document.activeElement === document.body) dutiesHeading.value?.focus()
}

function clearActionFeedback() {
  error.value = ''
  affectedProjects.value = []
  blockedRemoval.value = false
}

async function run(action: () => Promise<void>) {
  if (working.value) return
  busy.value = true
  clearActionFeedback()
  try {
    await action()
  } catch (failure) {
    if (failure instanceof ApiError && failure.status === 401) {
      emit('sessionExpired')
    } else if (failure instanceof ApiError) {
      stale.value = failure.code === 'VERSION_CONFLICT'
      const projects = failure.details?.projectIds
      affectedProjects.value = Array.isArray(projects) ? projects.filter((id) => typeof id === 'string') : []
      blockedRemoval.value = props.scope === 'project' && failure.details?.reason === 'OPEN_RESPONSIBILITIES'
      error.value = describeApiError(failure)
    } else {
      error.value = '暂时无法连接后端，可以用相同输入重试'
    }
  } finally {
    busy.value = false
  }
}

function inspect() {
  open.value = true
  role.value = props.member.role
  if (canViewDuties.value) clearActionFeedback()
}

function saveRole() {
  return run(async () => {
    const member = await command<ProjectMember | WorkspaceMember>(memberPath.value, {
      expectedVersion: props.member.version,
      role: role.value,
      ...(props.scope === 'project' ? { reason: roleReason.value.trim() } : {}),
    }, 'PATCH')
    emit('changed', member)
  })
}

function remove() {
  return run(async () => {
    const member = await command<ProjectMember | WorkspaceMember>(memberPath.value + '/remove', {
      expectedVersion: props.member.version,
      reason: removalReason.value.trim(),
      mode: mode.value,
    })
    emit('changed', member)
  })
}
</script>

<template>
  <div v-if="canChangeRole || canRemove || canViewDuties" class="access">
    <button v-if="!open" type="button" @click="inspect">{{ manager ? '管理成员' : '查看职责或离开' }}</button>
    <section v-else>
      <button type="button" :disabled="working" @click="open = false">收起</button>
      <p v-if="error" class="error" role="alert">{{ error }}</p>
      <template v-if="affectedProjectEntries.length">
        <ul class="affected-projects" aria-label="相关项目">
          <li v-for="project in affectedProjectEntries" :key="project.id">
            <RouterLink v-if="project.name" :to="{ name: 'project-members', params: { projectId: project.id } }">
              {{ project.name }}
            </RouterLink>
            <span v-else>项目 ID {{ project.id }}</span>
          </li>
        </ul>
        <p v-if="affectedProjectEntries.some(project => !project.name)">请联系无法打开的项目的管理员。</p>
      </template>
      <button v-if="stale" type="button" :disabled="working" @click="emit('changed')">刷新成员资格</button>
      <div v-if="canViewDuties">
        <h4 ref="dutiesHeading" tabindex="-1">未完成职责</h4>
        <p v-if="dutyError" class="error" role="alert">{{ describeApiError(dutyError, '暂时无法读取职责') }}</p>
        <button v-if="dutyError" type="button" :disabled="working" @click="retryDuties">重试读取职责</button>
        <p v-else-if="dutyLoading" role="status">正在读取职责…</p>
        <p v-if="duties && !duties.items.length">没有未完成职责。</p>
        <ul v-else-if="duties">
          <li v-for="task in duties.items" :key="task.taskId">
            {{ task.title }} · {{ taskStatusNames[task.status] }}
            <span v-if="task.assignee"> · 执行</span>
            <span v-if="task.reviewer"> · 确认</span>
            <button type="button" @click="emit('focusTask', task.taskId)">打开任务</button>
          </li>
        </ul>
        <p v-if="duties?.lastEffectiveOwner">这是当前唯一有效的项目管理员。</p>
      </div>

      <form v-if="canChangeRole" @submit.prevent="saveRole">
        <label>新角色
          <select v-model="role" :aria-describedby="scope === 'project' ? `project-role-help-${member.id}` : undefined">
            <option v-for="option in roles" :key="option.id" :value="option.id">{{ option.label }}</option>
          </select>
        </label>
        <p v-if="scope === 'project'" :id="`project-role-help-${member.id}`">仅查看成员可以查看项目，不能编辑或评论。</p>
        <label v-if="scope === 'project'">角色变更原因
          <input v-model="roleReason" required maxlength="60000">
        </label>
        <p v-if="role === 'OBSERVER' && member.role !== 'OBSERVER' && duties?.items.length">
          改为仅查看后，现有执行和确认职责会失效，需要项目管理员重新安排。
        </p>
        <button :disabled="working || stale || role === member.role">保存角色</button>
      </form>

      <form v-if="canRemove" @submit.prevent="remove">
        <label>撤权方式
          <select v-model="mode">
            <option value="REQUIRE_CLEAR">移交未完成职责后移除</option>
            <option value="REVOKE_NOW">立即撤权，保留职责待恢复</option>
          </select>
        </label>
        <label>移除或离开的原因 <input v-model="removalReason" required maxlength="60000"></label>
        <button :disabled="working || stale">{{ self ? '离开' : '移除成员' }}</button>
      </form>
    </section>
  </div>
</template>

<style scoped>
.access { margin-block: 0.35rem 0.8rem; }
section { padding: 0.65rem 0 0.2rem 0.75rem; border-left: 2px solid #dce3ec; }
form { display: grid; gap: 0.45rem; margin: 0.65rem 0; width: min(100%, 30rem); }
label { display: grid; gap: 0.35rem; }
button, select, input { font: inherit; padding: 0.32rem 0.55rem; }
button { justify-self: start; }
li button { margin-left: 0.55rem; }
.affected-projects { overflow-wrap: anywhere; }
.error { color: #a52832; }
</style>
