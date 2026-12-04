<script setup lang="ts">
import { computed, defineAsyncComponent, nextTick, onActivated, onUnmounted, ref, watch } from 'vue'
import { useQuery, useQueryClient } from '@tanstack/vue-query'
import { ArrowLeft, Link2, RefreshCw } from 'lucide-vue-next'
import { TabsContent, TabsList, TabsRoot, TabsTrigger } from 'reka-ui'
import type { Project, ProjectMember } from '@/api/directory'
import { taskStatusNames, type Task } from '@/api/tasks'
import { emptyScope, memberName, scopePayload } from '@/features/tasks/presentation'
import { taskKeys } from '@/features/tasks/queryKeys'
import TaskStatusBadge from '@/features/tasks/TaskStatusBadge.vue'
import TaskChecklist from '@/features/tasks/TaskChecklist.vue'
import { ApiError, describeApiError, request } from '@/shared/api/http'
import { createCommandSender } from '@/shared/api/commands'
import Disclosure from '@/shared/ui/Disclosure.vue'
import TaskScopeFields from '@/views/TaskScopeFields.vue'
import TaskExecutionNotes from '@/views/TaskExecutionNotes.vue'
import TaskDocumentReferences from '@/views/TaskDocumentReferences.vue'
import SubmissionPanel from '@/views/SubmissionPanel.vue'
import TaskDiscussion from '@/views/TaskDiscussion.vue'
import TaskLifecycleActions from '@/views/TaskLifecycleActions.vue'
import TaskRelations from '@/views/TaskRelations.vue'
import TaskBlockers from '@/views/TaskBlockers.vue'

const AiTaskDraftPanel = defineAsyncComponent(() => import('@/views/AiTaskDraftPanel.vue'))

const props = defineProps<{
  project: Project
  members: ProjectMember[]
  userId: string
  taskId: string
  section?: string
  submissionId?: string
  fullPage: boolean
  returnLabel: string
  canReturnToTask: boolean
  shareUrl: string
}>()
const emit = defineEmits<{
  changed: []
  sessionExpired: []
  checkAccess: []
  openTask: [id: string]
  close: []
  returnToTask: []
  locate: [section: string, submissionId?: string]
  draftChange: [taskId: string, dirty: boolean]
}>()

const cache = useQueryClient()
const path = `/projects/${props.project.id}/tasks`
const taskPath = `${path}/${props.taskId}`
const queryKey = taskKeys.detail(props.userId, props.project.id, props.taskId)
const command = createCommandSender()
const task = useQuery({
  queryKey,
  queryFn: ({ signal }) => request<Task>(taskPath, { signal }),
  refetchOnWindowFocus: true,
})
const hiddenForAccess = computed(() => task.error.value instanceof ApiError && [401, 403, 404].includes(task.error.value.status))
const selected = computed(() => hiddenForAccess.value ? undefined : task.data.value)
const busy = ref(false)
const error = ref('')
const editSection = ref<HTMLElement>()
const heading = ref<HTMLElement>()
const dependenciesOpen = ref(false)
const shareMessage = ref('')
const manualShare = ref(false)
const submissionPanel = ref<InstanceType<typeof SubmissionPanel>>()
const taskRelations = ref<InstanceType<typeof TaskRelations>>()
const stale = ref(false)
const editBase = ref<number>()
const editScope = ref(emptyScope())
const editReason = ref('')
const dutyBase = ref<number>()
const assignee = ref<string | null>(null)
const reviewer = ref<string | null>(null)
const assignmentReason = ref('')
const questionsChecked = ref(false)
const newScope = ref(emptyScope())
const creating = ref(false)
const childForm = ref<HTMLFormElement>()
const handoverOpen = ref(false)
const openBlockers = ref<number>()
const notesDirty = ref(false)
const referenceDirty = ref(false)
const blockerDirty = ref(false)
const checklistOpen = ref(false)
const checklistDirty = ref(false)
const checklistProgress = ref<string>()
const submissionDirty = ref(false)
const discussionDirty = ref(false)

const eligible = computed(() => props.members.filter((member) => member.effective && member.role !== 'OBSERVER'))
const canWrite = computed(() => props.project.status === 'ACTIVE' && props.project.currentRole !== 'OBSERVER')
const canOpenHandover = computed(() => canWrite.value
  || Boolean(sessionStorage.getItem(`workbench:handover:${props.userId}:${props.project.id}:${props.taskId}`)))
const tab = computed(() => props.section === 'submissions' || props.section === 'discussion' ? props.section : 'overview')
const refreshing = computed(() => task.isFetching.value
  || (tab.value === 'submissions' && submissionPanel.value?.refreshing)
  || (tab.value === 'overview' && dependenciesOpen.value && taskRelations.value?.refreshing))
const hasSubmissions = computed(() => selected.value && (selected.value.submissionCount > 0
  || ['IN_PROGRESS', 'IN_REVIEW', 'DONE', 'CANCELLED'].includes(selected.value.status)))
const dutyDirty = computed(() => Boolean(selected.value && dutyBase.value !== undefined))
const dirty = computed(() => !hiddenForAccess.value && (notesDirty.value || referenceDirty.value || blockerDirty.value || checklistDirty.value || submissionDirty.value
  || discussionDirty.value || editBase.value !== undefined || creating.value || dutyDirty.value))
watch(dirty, (value) => emit('draftChange', props.taskId, value), { immediate: true })
onUnmounted(() => emit('draftChange', props.taskId, false))

function displayMember(id: string | null) {
  return memberName(props.members, id)
}

function invalidDuty(id: string | null) {
  return id !== null && selected.value?.status !== 'DONE' && selected.value?.status !== 'CANCELLED'
    && !eligible.value.some((member) => member.id === id)
}

function focusHeading() {
  if (props.fullPage) return
  void nextTick(() => heading.value?.focus({ preventScroll: true }))
}

async function copyTaskLink() {
  try {
    await navigator.clipboard.writeText(props.shareUrl)
    shareMessage.value = '已复制任务链接'
    manualShare.value = false
  } catch {
    shareMessage.value = ''
    manualShare.value = true
  }
}

watch(() => props.shareUrl, () => {
  shareMessage.value = ''
  manualShare.value = false
})

async function refreshDetail() {
  if (tab.value === 'submissions' && submissionPanel.value) {
    submissionPanel.value.refresh()
    return
  }
  const previousVersion = selected.value?.version
  const result = await task.refetch()
  if (!result.isError && result.data?.version === previousVersion && tab.value === 'overview' && dependenciesOpen.value) {
    await taskRelations.value?.refresh()
  }
}

function checkTaskAccess() {
  void task.refetch()
  emit('checkAccess')
}

function focusBlocker(id?: string) {
  dependenciesOpen.value = true
  void nextTick(() => {
    const element = document.getElementById(id ? `blocker-${id}` : 'task-blockers')
    element?.scrollIntoView({ block: 'nearest' })
    element?.focus({ preventScroll: true })
  })
}

onActivated(() => {
  if (task.data.value) void task.refetch()
  if (props.section === 'blockers') focusBlocker()
  else focusHeading()
})
watch(() => props.section, (section) => {
  if (section === 'blockers') focusBlocker()
})
watch(selected, (current, previous) => {
  if (!current) return
  if (!dutyDirty.value) {
    assignee.value = current.assigneeMemberId
    reviewer.value = current.reviewerMemberId
  }
  if (!previous) {
    if (props.section === 'blockers') focusBlocker()
    else focusHeading()
  }
}, { immediate: true })
watch(task.error, (failure) => {
  if (!(failure instanceof ApiError)) return
  if (failure.status === 401) emit('sessionExpired')
  if (failure.status === 403 || failure.status === 404) emit('checkAccess')
})

async function run(operation: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    await operation()
  } catch (failure) {
    if (failure instanceof ApiError && failure.status === 401) {
      emit('sessionExpired')
    } else {
      stale.value ||= failure instanceof ApiError
        && ['VERSION_CONFLICT', 'ALREADY_ASSIGNED', 'STATE_CONFLICT'].includes(failure.code ?? '')
      error.value = describeApiError(failure)
      if (failure instanceof ApiError && [403, 404].includes(failure.status)) void task.refetch()
    }
  } finally {
    busy.value = false
  }
}

function setTab(value: string | number | undefined) {
  if (typeof value === 'string') emit('locate', value)
}

function showBlocker(id?: string) {
  emit('locate', 'blockers')
  focusBlocker(id)
}

async function refreshConflict() {
  const result = await task.refetch()
  if (result.data && !result.isError) stale.value = false
}

function adoptCurrentVersion() {
  if (!selected.value) return
  if (editBase.value !== undefined) editBase.value = selected.value.version
  if (dutyBase.value !== undefined) dutyBase.value = selected.value.version
}

function changed(updated?: Task) {
  if (updated) cache.setQueryData(queryKey, (current: Task | undefined) =>
    current && current.version > updated.version ? current : updated,
  )
  emit('changed')
}

function startEditing(current: Task) {
  editScope.value = scopePayload(current)
  editReason.value = ''
  editBase.value = current.version
  emit('locate', 'overview')
  void nextTick(() => editSection.value?.querySelector('input')?.focus())
}

function saveScope(current: Task) {
  return run(async () => {
    const updated = await command<Task>(`${taskPath}/scope`, {
      ...scopePayload(editScope.value), expectedVersion: editBase.value ?? current.version, reason: editReason.value.trim(),
    }, 'PATCH')
    editBase.value = undefined
    changed(updated)
  })
}

function advance(current: Task, action: 'ready' | 'claim' | 'start') {
  return run(async () => {
    const updated = await command<Task>(`${taskPath}/${action}`, { expectedVersion: current.version })
    questionsChecked.value = false
    changed(updated)
  })
}

function assign(current: Task) {
  return run(async () => {
    const updated = await command<Task>(`${taskPath}/assignment`, {
      expectedVersion: dutyBase.value ?? current.version,
      assigneeMemberId: assignee.value, reviewerMemberId: reviewer.value, reason: assignmentReason.value.trim(),
    }, 'PUT')
    dutyBase.value = undefined
    assignmentReason.value = ''
    changed(updated)
  })
}

async function startChild() {
  creating.value = true
  await nextTick()
  childForm.value?.querySelector('input')?.focus()
}

function createChild(current: Task) {
  return run(async () => {
    const created = await command<Task>(path, {
      ...scopePayload(newScope.value), parentTaskId: current.id, expectedParentVersion: current.version,
    })
    newScope.value = emptyScope()
    creating.value = false
    changed()
    emit('openTask', created.id)
  })
}
</script>

<template>
  <article class="detail" aria-label="任务详情">
    <header class="detail-header">
      <div class="utility">
        <button v-if="canReturnToTask" type="button" data-variant="quiet" class="back" @click="emit('returnToTask')">
          <ArrowLeft :size="17" aria-hidden="true" /> 返回上一任务
        </button>
        <button v-else type="button" data-variant="quiet" class="back" @click="emit('close')">
          <ArrowLeft :size="17" aria-hidden="true" /> <span>{{ returnLabel }}</span>
        </button>
        <RouterLink :to="{ name: 'project-overview', params: { projectId: project.id } }" class="detail-project">{{ project.name }}</RouterLink>
        <div class="panel-controls">
          <button v-if="selected && shareUrl" type="button" data-variant="quiet"
            title="复制任务链接" aria-label="复制任务链接" @click="copyTaskLink"><Link2 :size="17" aria-hidden="true" /></button>
          <button v-if="selected" type="button" data-variant="quiet" title="刷新任务详情" aria-label="刷新任务详情"
            :disabled="refreshing" @click="refreshDetail"><RefreshCw :size="16" aria-hidden="true" /></button>
        </div>
      </div>
      <p v-if="shareMessage" role="status" class="share-message">{{ shareMessage }}</p>
      <label v-if="manualShare" class="share-message">任务链接 <input :value="shareUrl" readonly @focus="($event.target as HTMLInputElement).select()"></label>
      <div class="task-heading">
        <h1 ref="heading" tabindex="-1">{{ selected?.title || '任务详情' }}</h1>
        <TaskStatusBadge v-if="selected" :status="selected.status" />
      </div>
      <template v-if="selected">
        <div class="actions next-actions">
          <button v-if="selected.allowedActions.includes('READY')" type="button"
            :disabled="busy || stale || (selected.openQuestions.length > 0 && !questionsChecked)"
            data-variant="primary" @click="advance(selected, 'ready')">整理就绪</button>
          <label v-if="selected.allowedActions.includes('READY') && selected.openQuestions.length">
            <input v-model="questionsChecked" type="checkbox"> 已解决影响范围或验收的疑问
          </label>
          <button v-if="selected.allowedActions.includes('CLAIM')" type="button" :disabled="busy || stale"
            data-variant="primary" @click="advance(selected, 'claim')">领取任务</button>
          <button v-if="selected.allowedActions.includes('START')" type="button" :disabled="busy || stale"
            data-variant="primary" @click="advance(selected, 'start')">开始执行</button>
          <button v-if="tab !== 'submissions' && selected.allowedActions.includes('SUBMIT')" type="button"
            data-variant="primary" @click="emit('locate', 'submissions')">填写成果</button>
          <button v-if="tab !== 'submissions' && selected.allowedActions.includes('APPROVE')" type="button"
            data-variant="primary" @click="emit('locate', 'submissions', selected.currentSubmissionId ?? undefined)">审阅本轮成果</button>
        </div>
      </template>
    </header>

    <div v-if="task.isPending.value" class="detail-state" aria-busy="true">
      <p class="visually-hidden" role="status">正在读取任务详情…</p>
      <div v-for="row in 3" :key="row" class="skeleton" aria-hidden="true"></div>
    </div>
    <div v-if="task.error.value || error" class="detail-state">
      <p role="alert">{{ task.error.value ? describeApiError(task.error.value) : error }}</p>
      <button v-if="task.error.value" type="button" @click="task.refetch()">重试读取</button>
      <button v-else-if="stale" type="button" :disabled="busy" @click="run(refreshConflict)">载入最新版本</button>
    </div>

    <TabsRoot v-if="selected" :model-value="tab" class="detail-body" @update:model-value="setTab">
      <TabsList aria-label="任务内容" class="detail-tabs">
        <TabsTrigger value="overview">概览</TabsTrigger>
        <TabsTrigger value="submissions">成果</TabsTrigger>
        <TabsTrigger value="discussion">讨论</TabsTrigger>
      </TabsList>

      <TabsContent v-show="tab === 'overview'" value="overview" force-mount class="detail-section">
        <div v-if="selected.goal || selected.expectedOutcome" class="task-summary"
          :class="{ 'summary-pair': selected.goal && selected.expectedOutcome }">
          <div v-if="selected.goal">
            <h2>目标</h2>
            <p>{{ selected.goal }}</p>
          </div>
          <div v-if="selected.expectedOutcome">
            <h2>预期成果</h2>
            <p>{{ selected.expectedOutcome }}</p>
          </div>
        </div>
        <p v-else class="summary-empty">任务目标待补充。</p>

        <div v-if="(editBase !== undefined && editBase !== selected.version) || (dutyDirty && dutyBase !== selected.version)" class="conflict">
          <p role="status">草稿已保留。核对最新任务内容后，可以采用当前版本。</p>
          <button type="button" :disabled="busy || stale" @click="adoptCurrentVersion">采用当前版本</button>
        </div>
        <div class="task-disclosures">
          <Disclosure title="交付要求">
            <template v-if="editBase === undefined">
              <h3>完成条件</h3>
              <ul v-if="selected.acceptanceCriteria.length">
                <li v-for="item in selected.acceptanceCriteria" :key="item.key">{{ item.text }}</li>
              </ul>
              <p v-else>暂无完成条件。</p>
              <template v-if="selected.openQuestions.length">
                <h3>待确认疑问</h3>
                <ul><li v-for="item in selected.openQuestions" :key="item.key">{{ item.text }}</li></ul>
              </template>
            </template>
            <div ref="editSection" class="edit-section">
              <button v-if="selected.allowedActions.includes('EDIT_SCOPE') && editBase === undefined" type="button"
                :disabled="busy || stale" @click="startEditing(selected)">编辑范围</button>
              <form v-if="editBase !== undefined && selected.allowedActions.includes('EDIT_SCOPE')" class="scope"
                @submit.prevent="saveScope(selected)">
                <TaskScopeFields v-model="editScope" />
                <label v-if="selected.status === 'READY' || selected.status === 'IN_PROGRESS'">
                  修改原因 <input v-model="editReason" required maxlength="60000">
                </label>
                <div class="actions">
                  <button data-variant="primary" :disabled="busy || stale || editBase !== selected.version">保存范围</button>
                  <button type="button" :disabled="busy" @click="editBase = undefined">收起</button>
                </div>
              </form>
            </div>
            <TaskDocumentReferences :task="selected" :project-id="project.id" :task-path="taskPath" :disabled="busy || stale"
              @draft-change="referenceDirty = $event" @updated="changed()" @check-access="checkTaskAccess"
              @session-expired="emit('sessionExpired')" />
          </Disclosure>

          <Disclosure v-model:open="dependenciesOpen" title="依赖与阻碍"
            :meta="openBlockers ? `${openBlockers} 项硬阻碍` : undefined">
            <TaskBlockers :task="selected" :path="taskPath" :disabled="busy || stale" @count="openBlockers = $event"
              @draft-change="blockerDirty = $event" @updated="changed($event)" @check-access="checkTaskAccess"
              @session-expired="emit('sessionExpired')" />
            <TaskRelations ref="taskRelations" :task="selected" :path="path" :query-key="queryKey" :disabled="busy || stale"
              @open="emit('openTask', $event)" @updated="changed($event)" @check-access="checkTaskAccess"
              @session-expired="emit('sessionExpired')" />
            <button v-if="selected.allowedActions.includes('ADD_CHILD') && !creating" type="button" :disabled="busy || stale"
              @click="startChild">新建子任务</button>
            <form v-if="creating && selected.allowedActions.includes('ADD_CHILD')" ref="childForm" class="scope"
              @submit.prevent="createChild(selected)">
              <h3>新建子任务</h3>
              <TaskScopeFields v-model="newScope" />
              <div class="actions">
                <button data-variant="primary" :disabled="busy || stale">创建任务</button>
                <button type="button" :disabled="busy" @click="creating = false">收起</button>
              </div>
            </form>
          </Disclosure>

          <Disclosure v-model:open="checklistOpen" title="执行清单" :meta="checklistProgress">
            <TaskChecklist :query-key="taskKeys.checklist(userId, project.id, taskId)" :path="`${taskPath}/checklist`"
              :open="checklistOpen" :can-edit="selected.allowedActions.includes('EDIT_CHECKLIST')"
              :disabled="busy || stale" @progress="checklistProgress = $event" @draft-change="checklistDirty = $event"
              @session-expired="emit('sessionExpired')" @check-access="checkTaskAccess" />
          </Disclosure>

          <Disclosure title="执行记录">
            <TaskExecutionNotes :task="selected" :path="taskPath" :disabled="busy || stale"
              @draft-change="notesDirty = $event" @updated="changed($event)"
              @check-access="checkTaskAccess" @session-expired="emit('sessionExpired')" />
            <button v-if="canOpenHandover" type="button" :aria-expanded="handoverOpen" @click="handoverOpen = !handoverOpen">
              AI 接手说明
            </button>
            <AiTaskDraftPanel v-if="canOpenHandover && handoverOpen"
              :project-id="project.id" :user-id="userId" :can-write="canWrite" :target-task="selected"
              @published="changed()" @refresh-task="changed()" @check-access="checkTaskAccess"
              @session-expired="emit('sessionExpired')" />
          </Disclosure>

          <Disclosure title="分派与管理">
            <dl>
              <template v-if="!selected.allowedActions.includes('ASSIGN')">
                <dt>执行者</dt><dd>{{ displayMember(selected.assigneeMemberId) }}<template v-if="invalidDuty(selected.assigneeMemberId)"> · 职责失效</template></dd>
                <dt>确认人</dt><dd>{{ displayMember(selected.reviewerMemberId) }}<template v-if="invalidDuty(selected.reviewerMemberId)"> · 职责失效</template></dd>
              </template>
              <dt>任务版本</dt><dd>{{ selected.version }}</dd>
              <template v-if="selected.terminalReason">
                <dt>取消原因</dt><dd>{{ selected.terminalReason }}</dd>
                <dt v-if="selected.cancelledFromStatus">取消前状态</dt>
                <dd v-if="selected.cancelledFromStatus">{{ taskStatusNames[selected.cancelledFromStatus] }}</dd>
              </template>
            </dl>
            <p v-if="project.currentRole === 'OWNER' && selected.status === 'IN_REVIEW' && invalidDuty(selected.assigneeMemberId)">
              执行者的职责已失效。撤回本轮成果后可更换执行者。
            </p>
            <form v-if="selected.allowedActions.includes('ASSIGN')" class="actions assignment" @submit.prevent="assign(selected)">
              <label>执行者
                <select v-model="assignee" :disabled="selected.status === 'IN_REVIEW'" @change="dutyBase ??= selected.version">
                  <option :value="null">未分派</option>
                  <option v-for="member in eligible" :key="member.id" :value="member.id">{{ member.user.displayName }}</option>
                </select>
              </label>
              <label>确认人
                <select v-model="reviewer" @change="dutyBase ??= selected.version">
                  <option v-if="selected.status !== 'IN_REVIEW'" :value="null">未分派</option>
                  <option v-for="member in eligible" :key="member.id" :value="member.id">{{ member.user.displayName }}</option>
                </select>
              </label>
              <label v-if="selected.status === 'IN_PROGRESS' && assignee !== selected.assigneeMemberId">
                移交原因 <input v-model="assignmentReason" required maxlength="60000" @input="dutyBase ??= selected.version">
              </label>
              <button :disabled="busy || stale || (dutyDirty && dutyBase !== selected.version)">保存分派</button>
            </form>

            <TaskLifecycleActions :task="selected" :path="taskPath" :disabled="busy || stale"
              @updated="changed()" @open="emit('openTask', $event)" @session-expired="emit('sessionExpired')" />
          </Disclosure>
        </div>
      </TabsContent>

      <TabsContent v-show="tab === 'submissions'" value="submissions" force-mount class="detail-section">
        <SubmissionPanel v-if="hasSubmissions" ref="submissionPanel" :project-id="project.id" :task="selected" :task-path="taskPath"
          :members="members" :preferred-submission-id="submissionId"
          @draft-change="submissionDirty = $event" @select-submission="emit('locate', 'submissions', $event)"
          @session-expired="emit('sessionExpired')" @check-access="checkTaskAccess" @updated="changed()"
          @open-task="emit('openTask', $event)" @open-blocker="showBlocker" />
        <p v-else>暂无成果记录。</p>
      </TabsContent>

      <TabsContent v-show="tab === 'discussion'" value="discussion" force-mount class="detail-section">
        <TaskDiscussion :project="project" :task-id="selected.id" :user-id="userId" :members="members"
          @draft-change="discussionDirty = $event" @session-expired="emit('sessionExpired')"
          @check-access="checkTaskAccess" />
      </TabsContent>
    </TabsRoot>
  </article>
</template>

<style scoped>
.detail { min-width: 0; padding: var(--space-4) var(--space-5) 0; border: 1px solid var(--color-divider); border-radius: var(--radius-overlay); background: var(--color-surface); overflow-wrap: anywhere; }
.detail-header, .detail-section, .detail-state { min-width: 0; }
.utility, .actions, .panel-controls {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2);
}
.utility { justify-content: start; }
.detail-project { min-width: 0; color: var(--color-text-muted); text-decoration: none; }
.detail-project:hover { color: var(--color-accent); text-decoration: underline; }
.back { min-width: 0; padding-inline: 0 var(--space-2); color: var(--color-accent); text-align: start; }
.back :deep(svg) { flex: none; }
.back span { min-width: 0; overflow-wrap: anywhere; }
.panel-controls { margin-inline-start: auto; }
.panel-controls button { width: 2.75rem; padding-inline: 0; color: var(--color-text-muted); }
.task-heading { display: flex; flex-wrap: wrap; align-items: center; gap: var(--space-1) var(--space-3); margin-block: var(--space-2) var(--space-3); }
h1 { margin: 0; font-size: 1.5rem; font-weight: 670; }
h1:focus-visible { outline: none; text-decoration: underline 2px var(--color-focus); text-underline-offset: .18em; }
.share-message { margin: var(--space-1) 0; color: var(--color-accent); font-size: .8125rem; }
label.share-message { display: grid; gap: var(--space-1); }
.next-actions { margin-block-end: var(--space-3); }
.next-actions:empty { display: none; }
.detail-tabs {
  display: flex;
  gap: var(--space-2);
  border-bottom: 1px solid var(--color-divider);
}
.detail-tabs button { border-color: transparent; border-radius: 0; border-bottom: 2px solid transparent; color: var(--color-text-muted); }
.detail-tabs button[data-state="active"] { color: var(--color-accent); border-bottom-color: var(--color-accent); font-weight: 600; }
.detail-section, .detail-state { padding-block: var(--space-4) var(--space-6); }
.detail-section[data-state="inactive"] { display: none; }
h3 { font-size: .9375rem; }
.task-summary {
  display: grid;
  gap: var(--space-4);
  padding: var(--space-3) var(--space-4);
  border-radius: var(--radius-control);
  background: var(--color-canvas);
}
.task-summary h2 { margin: 0 0 var(--space-1); font-size: .875rem; color: var(--color-text-muted); }
.task-summary p { margin: 0; max-width: 70ch; font-size: 1rem; white-space: pre-wrap; }
.summary-empty { margin: 0; color: var(--color-text-muted); }
.task-disclosures { margin-top: var(--space-5); border-top: 1px solid var(--color-divider); }
.task-disclosures :deep(h3:first-child) { margin-top: 0; }
dl { display: grid; grid-template-columns: auto minmax(0, 1fr); gap: var(--space-2) var(--space-4); margin: 0; }
dt { color: var(--color-text-muted); }
dd { margin: 0; white-space: pre-wrap; }
.scope, .scope label, .assignment label { display: grid; gap: var(--space-2); }
.assignment { align-items: end; margin-top: var(--space-3); }
.scope { margin-block: var(--space-3); }
.edit-section { margin-top: var(--space-4); }
.conflict { margin-block: var(--space-3); padding: var(--space-2); color: var(--color-review); background: var(--color-review-bg); }
@media (min-width: 1024px) { .task-summary.summary-pair { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
@media (max-width: 767px) { .detail { padding: var(--space-2) var(--space-3) 0; } }
</style>
