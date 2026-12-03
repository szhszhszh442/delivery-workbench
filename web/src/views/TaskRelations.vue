<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { keepPreviousData, useQuery } from '@tanstack/vue-query'
import { ApiError, describeApiError, request } from '@/shared/api/http'
import { createCommandSender } from '@/shared/api/commands'
import type { taskKeys } from '@/features/tasks/queryKeys'
import { list } from '../api/directory'
import { getTasks, taskStatusNames, type Task, type TaskSummary, type TaskStatus } from '../api/tasks'

interface Relation {
  id: string
  fromTaskId: string
  toTaskId: string
  fromTitle: string
  toTitle: string
  fromStatus: TaskStatus
  toStatus: TaskStatus
  fromVersion: number
  toVersion: number
  reason: string
}

interface RelationChange {
  task: Task
  relation: Relation
}

const props = defineProps<{
  task: Task
  path: string
  queryKey: ReturnType<typeof taskKeys.detail>
  disabled: boolean
}>()
const emit = defineEmits<{ open: [id: string]; updated: [task?: Task]; sessionExpired: []; checkAccess: [] }>()
const command = createCommandSender()
const section = ref<HTMLElement>()
const children = ref<TaskSummary[]>()
const parent = ref<Task>()
const relations = ref<Relation[]>()
const pickerOpen = ref(false)
const searchInput = ref<HTMLInputElement>()
const search = ref('')
const queryText = ref('')
const page = ref(1)
const otherId = ref('')
const reason = ref('')
const removeReason = ref('')
const exclusionReason = ref('')
const busy = ref(false)
const reading = ref(false)
const error = ref('')
const readError = ref('')
const conflict = ref(false)
let refreshQueued = false
const incoming = computed(() => relations.value?.filter(relation => relation.toTaskId === props.task.id) ?? [])
const outgoing = computed(() => relations.value?.filter(relation => relation.fromTaskId === props.task.id) ?? [])
const canEditRelations = computed(() => props.task.allowedActions.includes('EDIT_RELATIONS'))
const candidateQuery = useQuery(computed(() => {
  const requestedPage = page.value
  const q = queryText.value
  return {
    queryKey: [...props.queryKey, 'relation-candidates', q, requestedPage],
    enabled: pickerOpen.value && canEditRelations.value,
    queryFn: ({ signal }: { signal: AbortSignal }) => getTasks(props.path, requestedPage, {
      status: '', assigneeMemberId: '', q,
    }, signal),
    placeholderData: keepPreviousData,
  }
}))
const candidatePage = candidateQuery.data
const candidateLoading = candidateQuery.isFetching
const candidateError = candidateQuery.error
const candidates = computed(() => candidateError.value || candidateQuery.isPlaceholderData.value ? [] :
  candidatePage.value?.items.filter(item => item.id !== props.task.id && item.status !== 'IN_REVIEW') ?? [])
const selectedCandidate = computed(() => candidates.value.find(item => item.id === otherId.value))
const lastPage = computed(() => candidatePage.value ? Math.max(1, Math.ceil(candidatePage.value.total / candidatePage.value.pageSize)) : 1)

async function openPicker() {
  pickerOpen.value = true
  await nextTick()
  searchInput.value?.focus()
}

function searchCandidates() {
  const q = search.value.trim()
  if (q === queryText.value && page.value === 1) {
    void candidateQuery.refetch()
    return
  }
  queryText.value = q
  page.value = 1
}

function checkAccess(failure: unknown) {
  if (!(failure instanceof ApiError)) return
  if (failure.status === 401) emit('sessionExpired')
  if (failure.status === 403 || failure.status === 404) emit('checkAccess')
}

function accessRejected(failure: unknown) {
  return failure instanceof ApiError && [401, 403, 404].includes(failure.status)
}

function readValue<T>(result: PromiseSettledResult<T>, previous?: T) {
  if (result.status === 'fulfilled') return result.value
  if (!accessRejected(result.reason)) return previous
}

watch(candidateError, checkAccess)
watch([page, queryText], () => { otherId.value = '' })
watch(canEditRelations, (allowed) => {
  if (allowed) return
  pickerOpen.value = false
  otherId.value = ''
})

async function load() {
  refreshQueued = false
  reading.value = true
  const results = await Promise.allSettled([
    list<TaskSummary>(`${props.path}?parentTaskId=${props.task.id}`),
    request<Relation[]>(`${props.path}/${props.task.id}/relations`),
    props.task.parentTaskId ? request<Task>(`${props.path}/${props.task.parentTaskId}`) : Promise.resolve(undefined),
  ])
  reading.value = false
  const accessFailure = results.find(result => result.status === 'rejected' && accessRejected(result.reason))
  if (accessFailure?.status === 'rejected') checkAccess(accessFailure.reason)
  if (refreshQueued && !accessFailure) return false
  children.value = readValue(results[0], children.value)
  relations.value = readValue(results[1], relations.value)
  parent.value = readValue(results[2], parent.value)
  const failure = results.find(result => result.status === 'rejected')
  readError.value = failure ? describeApiError(failure.reason, '暂时无法读取任务关系') : ''
  return !failure
}
async function run(operation: () => Promise<unknown>, read = false) {
  if (busy.value) return
  busy.value = true
  if (!read) error.value = ''
  try { await operation() } catch (failure) {
    checkAccess(failure)
    error.value = describeApiError(failure, '暂时无法处理任务关系')
    if (failure instanceof ApiError && failure.status === 409) {
      conflict.value = false
      const refreshed = await load()
      const candidate = pickerOpen.value && canEditRelations.value ? await candidateQuery.refetch() : undefined
      emit('updated')
      conflict.value = refreshed && !candidate?.isError
    }
  } finally {
    busy.value = false
    if (refreshQueued) void run(load, true)
  }
}

async function retryRead(event: MouseEvent) {
  const hadFocus = document.activeElement === event.currentTarget
  await run(load, true)
  await nextTick()
  if (hadFocus && !readError.value && document.activeElement === document.body) section.value?.focus()
}

function add() {
  return run(async () => {
    const other = selectedCandidate.value
    if (!other || candidateLoading.value) return
    const { task, relation } = await command<RelationChange>(`${props.path}/${props.task.id}/relations`, {
      expectedVersion: props.task.version, otherTaskId: other.id, expectedOtherVersion: other.version,
      kind: 'PRECEDES', direction: 'INCOMING', reason: reason.value.trim(),
    })
    if (relations.value && task.version > props.task.version) {
      relations.value = [...relations.value.filter(item => item.id !== relation.id), relation]
    }
    otherId.value = ''; reason.value = ''; conflict.value = false
    emit('updated', task)
  })
}
function remove(relation: Relation) {
  return run(async () => {
    const otherVersion = relation.fromTaskId === props.task.id ? relation.toVersion : relation.fromVersion
    const { task } = await command<RelationChange>(`${props.path}/${props.task.id}/relations/${relation.id}`, {
      expectedVersion: props.task.version, expectedOtherVersion: otherVersion, reason: removeReason.value.trim(),
    }, 'DELETE')
    if (task.version > props.task.version) relations.value = relations.value?.filter(item => item.id !== relation.id)
    removeReason.value = ''; conflict.value = false
    emit('updated', task)
  })
}

function excludeFromParent() {
  if (!parent.value) return
  const expectedParentVersion = parent.value.version
  return run(async () => {
    const task = await command<Task>(`${props.path}/${props.task.id}/exclude-from-parent`, {
      expectedVersion: props.task.version,
      expectedParentVersion,
      reason: exclusionReason.value.trim(),
    })
    exclusionReason.value = ''
    conflict.value = false
    emit('updated', task)
  })
}
function refresh() {
  if (!busy.value) return run(load, true)
  refreshQueued = true
}

watch([() => props.task.id, () => props.task.version], refresh, { immediate: true })
defineExpose({ refresh, refreshing: reading })
</script>

<template>
  <section id="task-relations" ref="section" class="relations" tabindex="-1" aria-labelledby="task-relations-title">
    <h4 id="task-relations-title">任务关系</h4>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="conflict">任务关系已刷新，输入已保留。请核对最新版本后重试。</p>
    <div v-if="readError">
      <p class="error" role="alert">{{ readError }}</p>
      <button type="button" :disabled="busy" @click="retryRead">重试读取任务关系</button>
    </div>
    <p v-else-if="reading && (!children || !relations || (task.parentTaskId && !parent))" role="status">正在读取任务关系…</p>
    <p v-if="parent">父任务：<button type="button" @click="emit('open', parent.id)">{{ parent.title }}</button> · {{ taskStatusNames[parent.status] }}</p>
    <p v-if="task.parentExclusionReason">已排除出父任务范围 · {{ task.parentExclusionReason }}</p>
    <form v-if="parent && task.allowedActions.includes('EXCLUDE_FROM_PARENT')" @submit.prevent="excludeFromParent">
      <label>排除原因 <input v-model="exclusionReason" maxlength="500" required></label>
      <button :disabled="busy || disabled || !exclusionReason.trim()">从父任务范围排除</button>
    </form>
    <p>直接子任务</p>
    <ul v-if="children?.length"><li v-for="child in children" :key="child.id">
      <button type="button" @click="emit('open', child.id)">{{ child.title }}</button> · {{ taskStatusNames[child.status] }}
      <span v-if="child.parentExclusionReason"> · 已排除出范围</span>
    </li></ul>
    <p v-else-if="children">暂无子任务。</p>
    <p>前置任务（须先完成）</p>
  <ul v-if="incoming.length"><li v-for="relation in incoming" :key="relation.id">
      <button type="button" @click="emit('open', relation.fromTaskId)">{{ relation.fromTitle }}</button> · {{ taskStatusNames[relation.fromStatus] }}
      <span v-if="relation.reason"> · {{ relation.reason }}</span>
      <button v-if="canEditRelations && relation.fromStatus !== 'IN_REVIEW'" type="button" :disabled="busy || disabled || !removeReason.trim()" @click="remove(relation)">移除前置</button>
    </li></ul>
    <p v-else-if="relations">暂无前置任务。</p>
    <p>后续任务（等待本任务完成）</p>
  <ul v-if="outgoing.length"><li v-for="relation in outgoing" :key="relation.id">
      <button type="button" @click="emit('open', relation.toTaskId)">{{ relation.toTitle }}</button> · {{ taskStatusNames[relation.toStatus] }}
    </li></ul>
    <p v-else-if="relations">暂无后续任务。</p>
    <label v-if="canEditRelations && incoming.length">移除原因 <input v-model="removeReason" maxlength="500"></label>
    <template v-if="canEditRelations">
      <button v-if="!pickerOpen" type="button" :disabled="disabled" @click="openPicker">选择前置任务</button>
      <template v-else>
        <form class="candidate-search" @submit.prevent="searchCandidates">
          <label>前置任务标题 <input ref="searchInput" v-model="search" type="search" maxlength="200" :disabled="busy"></label>
          <button :disabled="busy">搜索</button>
        </form>
        <p v-if="candidateLoading" role="status">正在读取候选任务…</p>
        <template v-else-if="candidateError">
          <p class="error" role="alert">{{ describeApiError(candidateError, '暂时无法读取候选任务') }}</p>
          <button type="button" @click="candidateQuery.refetch()">重试读取候选任务</button>
        </template>
        <p v-else-if="!candidates.length">{{ candidatePage?.total ? '本页暂无可选任务。' : '没有匹配的任务。' }}</p>
        <div v-if="candidatePage && (lastPage > 1 || page > 1)" class="candidate-pages" aria-label="候选任务分页" role="group">
          <button type="button" aria-label="上一页候选任务" :disabled="busy || candidateLoading || page === 1"
            @click="page--">上一页</button>
          <span>第 {{ page }} / {{ Math.max(page, lastPage) }} 页</span>
          <button type="button" aria-label="下一页候选任务" :disabled="busy || candidateLoading || page >= lastPage"
            @click="page++">下一页</button>
        </div>
        <form @submit.prevent="add">
          <label>前置任务候选
            <select v-model="otherId" :disabled="busy || candidateLoading || !candidates.length" required>
              <option value="">选择任务</option>
              <option v-for="candidate in candidates" :key="candidate.id" :value="candidate.id">{{ candidate.title }} · {{ taskStatusNames[candidate.status] }}</option>
            </select>
          </label>
          <label>关系原因 <input v-model="reason" maxlength="500" :disabled="busy" required></label>
          <button :disabled="busy || disabled || candidateLoading || !selectedCandidate || !reason.trim()">添加前置</button>
        </form>
      </template>
    </template>
  </section>
</template>
<style scoped>
.relations { margin-block: 1rem; padding-top: .75rem; border-top: 1px solid #dce3ec; }
form, label { display: grid; gap: .5rem; } form { max-width: 36rem; }
button, input, select { font: inherit; padding: .45rem .65rem; } button { justify-self: start; }
.candidate-search { margin-block: var(--space-3); }
.candidate-pages { display: flex; flex-wrap: wrap; align-items: center; gap: var(--space-2); margin-block: var(--space-2); }
input, select { min-width: 0; width: 100%; }
.error { color: #a52832; }
</style>
