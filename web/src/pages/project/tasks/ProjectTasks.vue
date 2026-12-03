<script setup lang="ts">
import { computed, nextTick, onUnmounted, ref, watch } from 'vue'
import { useQueries } from '@tanstack/vue-query'
import { Plus, RefreshCw, Search, SlidersHorizontal, X } from 'lucide-vue-next'
import { PopoverContent, PopoverPortal, PopoverRoot, PopoverTrigger } from 'reka-ui'
import { useRoute, useRouter } from 'vue-router'
import { getTasks, taskStatuses, taskStatusNames, type Task, type TaskStatus } from '@/api/tasks'
import type { Project, ProjectMember } from '@/api/directory'
import { emptyScope, memberName, scopePayload } from '@/features/tasks/presentation'
import { taskKeys } from '@/features/tasks/queryKeys'
import { ApiError, describeApiError } from '@/shared/api/http'
import { createCommandSender } from '@/shared/api/commands'
import TaskBoard from '@/views/TaskBoard.vue'
import TaskScopeFields from '@/views/TaskScopeFields.vue'

const props = defineProps<{
  project: Project
  members: ProjectMember[]
  userId: string
  selectedId?: string
  checkingProject: boolean
}>()
const emit = defineEmits<{ openTask: [id: string]; changed: []; sessionExpired: []; checkProject: []; draftChange: [dirty: boolean] }>()
const route = useRoute()
const router = useRouter()
const path = `/projects/${props.project.id}/tasks`
const projectKey = taskKeys.project(props.userId, props.project.id)
const command = createCommandSender()
const queryText = computed(() => typeof route.query.q === 'string' ? route.query.q.trim().slice(0, 200) : '')
const search = ref(queryText.value)
const status = computed(() => taskStatuses.find((value) => value === route.query.status) ?? '')
const assignee = computed(() => typeof route.query.assignee === 'string' ? route.query.assignee : '')
const boardPages = ref<Partial<Record<TaskStatus, number>>>({})
const creating = ref(false)
const newScope = ref(emptyScope())
const draftPayload = computed(() => scopePayload(newScope.value))
const draftDirty = computed(() => {
  const { title, goal, expectedOutcome, acceptanceCriteria, openQuestions } = draftPayload.value
  return Boolean(title || goal || expectedOutcome || acceptanceCriteria.length || openQuestions.length)
})
const saving = ref(false)
const createError = ref('')
const createForm = ref<HTMLFormElement>()
const canCreate = computed(() => props.project.status === 'ACTIVE' && props.project.currentRole !== 'OBSERVER')
const filterCount = computed(() => Number(Boolean(status.value)) + Number(Boolean(assignee.value)))
const hasFilters = computed(() => Boolean(queryText.value || status.value || assignee.value))

watch(queryText, (value) => { search.value = value })
watch([queryText, status, assignee], () => { boardPages.value = {} })
watch(draftDirty, (dirty) => emit('draftChange', dirty), { immediate: true })
onUnmounted(() => emit('draftChange', false))

function changeQuery(next: Record<string, string | undefined>) {
  return router.replace({
    name: 'project-tasks', params: { projectId: props.project.id },
    query: { ...route.query, view: undefined, page: undefined, ...next },
  })
}

function applySearch() {
  search.value = search.value.trim()
  return changeQuery({ q: search.value || undefined })
}

function clearFilters() {
  return changeQuery({ q: undefined, status: undefined, assignee: undefined })
}

async function loadPage(page: number, taskStatus: TaskStatus, signal: AbortSignal) {
  const filters = { status: taskStatus, assigneeMemberId: assignee.value, q: queryText.value }
  const result = await getTasks(path, page, filters, signal)
  const last = Math.max(1, Math.ceil(result.total / result.pageSize))
  return result.page > last ? getTasks(path, last, filters, signal) : result
}

const lanes = computed(() => status.value ? [status.value] : taskStatuses)
const board = useQueries({
  queries: () => lanes.value.map((lane) => {
    const columnPage = boardPages.value[lane] ?? 1
    return {
      queryKey: [...projectKey, 'board', lane, queryText.value, assignee.value, columnPage],
      queryFn: ({ signal }: { signal: AbortSignal }) => loadPage(columnPage, lane, signal),
    }
  }),
})
const columns = computed(() => lanes.value.flatMap((lane, index) => {
  const query = board.value[index]
  return query ? [{ ...query, taskStatus: lane }] : []
}))
const loading = computed(() => columns.value.some((column) => column.isFetching))
const accessError = computed(() => columns.value.map((column) => column.error)
  .find((failure): failure is ApiError => failure instanceof ApiError && [401, 403, 404].includes(failure.status)))

watch(accessError, (failure) => {
  if (!failure) return
  if (failure.status === 401) emit('sessionExpired')
  if (failure.status === 403 || failure.status === 404) emit('checkProject')
})

function refresh() {
  emit('checkProject')
  columns.value.forEach((column) => { void column.refetch() })
}

async function showCreate() {
  creating.value = true
  await nextTick()
  createForm.value?.querySelector('input')?.focus()
}

async function createTask() {
  if (saving.value || !canCreate.value) return
  saving.value = true
  createError.value = ''
  try {
    const task = await command<Task>(path, draftPayload.value)
    newScope.value = emptyScope()
    creating.value = false
    await clearFilters()
    emit('changed')
    emit('openTask', task.id)
  } catch (failure) {
    if (failure instanceof ApiError && failure.status === 401) {
      emit('sessionExpired')
      return
    }
    createError.value = describeApiError(failure)
    if (failure instanceof ApiError && ([403, 404].includes(failure.status) || failure.code === 'STATE_CONFLICT')) {
      emit('checkProject')
    }
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <section class="tasks" aria-labelledby="tasks-title">
    <h2 id="tasks-title" class="visually-hidden">项目任务</h2>
    <div class="task-toolbar">
      <div class="toolbar-search">
        <form role="search" aria-label="搜索项目任务" class="search" @submit.prevent="applySearch">
          <label class="visually-hidden" for="task-title-search">任务标题</label>
          <button type="submit" aria-label="搜索任务"><Search :size="17" aria-hidden="true" /></button>
          <input id="task-title-search" v-model="search" type="search" maxlength="200" placeholder="搜索任务">
        </form>
        <PopoverRoot>
          <PopoverTrigger as-child>
            <button type="button" class="filter-button" :data-active="filterCount > 0" aria-label="筛选任务">
              <SlidersHorizontal :size="17" aria-hidden="true" /> 筛选
              <span v-if="filterCount" class="filter-count">{{ filterCount }}</span>
            </button>
          </PopoverTrigger>
          <PopoverPortal>
            <PopoverContent as-child align="end" :side-offset="8" :collision-padding="16">
              <div class="filter-popover">
                <label for="task-status-filter">任务状态</label>
                <select id="task-status-filter" :value="status"
                  @change="changeQuery({ status: ($event.target as HTMLSelectElement).value || undefined })">
                  <option value="">全部状态</option>
                  <option v-for="value in taskStatuses" :key="value" :value="value">{{ taskStatusNames[value] }}</option>
                </select>
                <label for="task-assignee-filter">执行者</label>
                <select id="task-assignee-filter" :value="assignee"
                  @change="changeQuery({ assignee: ($event.target as HTMLSelectElement).value || undefined })">
                  <option value="">全部执行者</option>
                  <option v-for="member in members" :key="member.id" :value="member.id">{{ member.user.displayName }}</option>
                </select>
              </div>
            </PopoverContent>
          </PopoverPortal>
        </PopoverRoot>
        <button type="button" class="refresh-button" data-variant="quiet" title="刷新任务" aria-label="刷新任务"
          :disabled="loading || checkingProject" @click="refresh"><RefreshCw :size="17" aria-hidden="true" /></button>
      </div>

      <div v-if="$slots.actions || (canCreate && !creating)" class="task-actions toolbar-actions">
        <slot name="actions" />
        <button v-if="canCreate && !creating" type="button" class="create-button" data-variant="primary"
          aria-label="新建任务" @click="showCreate">
          <Plus :size="17" aria-hidden="true" /> 新建<span class="wide-label">任务</span>
        </button>
      </div>

      <div v-if="filterCount" class="applied-filters">
        <button v-if="status" type="button" :aria-label="`清除状态筛选 ${taskStatusNames[status]}`"
          @click="changeQuery({ status: undefined })">{{ taskStatusNames[status] }} <X :size="13" aria-hidden="true" /></button>
        <button v-if="assignee" type="button" :aria-label="`清除执行者筛选 ${memberName(members, assignee)}`"
          @click="changeQuery({ assignee: undefined })">{{ memberName(members, assignee) }} <X :size="13" aria-hidden="true" /></button>
      </div>
    </div>
    <slot name="beforeTasks" />

    <p v-if="creating && createError" class="create-error" role="alert">{{ createError }}</p>
    <form v-if="creating && canCreate" ref="createForm" class="create-form" @submit.prevent="createTask">
      <h3>新建任务</h3>
      <TaskScopeFields v-model="newScope" />
      <div class="task-actions">
        <button data-variant="primary" :disabled="saving">创建任务</button>
        <button type="button" :disabled="saving" @click="creating = false">收起</button>
      </div>
    </form>

    <TaskBoard :columns="columns" :selected-id="selectedId" :member-name="id => memberName(members, id)"
      @open="emit('openTask', $event)" @paginate="(lane, next) => { boardPages = { ...boardPages, [lane]: next } }">
      <template #empty>
        <div class="board-empty">
          <p role="status">{{ hasFilters ? '没有符合筛选条件的任务。' : '项目还没有任务。' }}</p>
          <button v-if="hasFilters" type="button" @click="clearFilters">清除筛选</button>
        </div>
      </template>
    </TaskBoard>
  </section>
</template>

<style scoped>
.tasks { min-width: 0; }
.task-toolbar { display: grid; grid-template-columns: minmax(0, 1fr); gap: var(--space-2); margin-bottom: var(--space-4); }
.task-actions, .toolbar-search, .applied-filters, .board-empty {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2);
}
.task-actions { min-width: 0; }
.toolbar-actions { justify-content: flex-end; }
.create-button { gap: var(--space-1); font-weight: 650; }
.wide-label { margin-inline-start: calc(-1 * var(--space-1)); }
.toolbar-search { flex-wrap: nowrap; }
.search {
  display: flex;
  flex: 1 1 0;
  align-items: center;
  min-width: 0;
  gap: var(--space-1);
  border-radius: var(--radius-control);
  border: 1px solid var(--color-divider);
  background: var(--color-canvas);
}
.search:focus-within { border-color: var(--color-focus); }
.search button { flex: none; padding-inline: var(--space-3); border-color: transparent; color: var(--color-text-muted); background: transparent; }
.search input { flex: 1; min-width: 0; padding-inline: 0 var(--space-2); border: 0; background: transparent; }
.search input:focus-visible { outline-offset: -2px; }
.search input::placeholder { color: var(--color-text-muted); }
.filter-button { border-color: var(--color-divider); white-space: nowrap; }
.filter-button[data-active="true"] { background: var(--color-selected); color: var(--color-accent); }
.filter-count { font-size: .75rem; font-variant-numeric: tabular-nums; }
.refresh-button { min-width: 2.25rem; flex: none; color: var(--color-text-muted); }
.filter-popover {
  z-index: 7;
  display: grid;
  gap: var(--space-2);
  width: min(17rem, calc(100vw - 2rem));
  padding: var(--space-4);
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-overlay);
  background: var(--color-surface);
  box-shadow: var(--shadow-overlay);
}
.filter-popover label { font-weight: 600; }
.filter-popover select { width: 100%; }
.filter-popover select + label { margin-top: var(--space-2); }
.applied-filters button { min-height: 2rem; border-color: transparent; background: var(--color-selected); color: var(--color-accent); font-size: .8125rem; }
.board-empty { justify-content: center; padding: var(--space-3); color: var(--color-text-muted); }
.board-empty p { margin: 0; }
.create-form { display: grid; gap: var(--space-3); margin-bottom: var(--space-4); }
.create-form h3 { margin: 0; }
.create-error { color: var(--color-error); }
@media (min-width: 768px) {
  .task-toolbar { grid-template-columns: minmax(0, 1fr) auto; align-items: center; column-gap: var(--space-3); }
  .toolbar-search { width: min(100%, 28rem); min-width: 0; }
  .applied-filters { grid-column: 1 / -1; }
}
@media (max-width: 767px) {
  .wide-label { display: none; }
  .filter-button { padding-inline: var(--space-2); gap: var(--space-1); }
  .refresh-button { min-width: 2.75rem; }
  .applied-filters button { min-height: 2.75rem; }
}
</style>
