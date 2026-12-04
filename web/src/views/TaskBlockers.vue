<script setup lang="ts">
import { computed, nextTick, onUnmounted, ref, watch } from 'vue'
import { ApiError, describeApiError, request } from '@/shared/api/http'
import { createCommandSender } from '@/shared/api/commands'
import type { Task } from '../api/tasks'

interface Blocker {
  id: string
  reason: string
  status: 'OPEN' | 'RESOLVED'
  resolution: string | null
  version: number
}

interface AddBlocker {
  expectedVersion: number
  reason: string
  severity: 'HARD'
}

interface ResolveBlocker {
  expectedTaskVersion: number
  expectedVersion: number
  resolution: string
}

const props = defineProps<{ task: Task; path: string; disabled: boolean }>()
const emit = defineEmits<{ updated: [task?: Task]; sessionExpired: []; checkAccess: []; count: [open: number]; draftChange: [dirty: boolean] }>()
const command = createCommandSender()
const blockers = ref<Blocker[]>()
const section = ref<HTMLElement>()
const reason = ref('')
const resolutions = ref<Record<string, string>>({})
const busy = ref(false)
const error = ref('')
const readError = ref('')
const conflict = ref(false)
let pendingAdd: AddBlocker | undefined
const pendingResolutions = ref<Record<string, ResolveBlocker>>({})
const dirty = computed(() => props.task.allowedActions.includes('MANAGE_BLOCKERS') && Boolean(
  reason.value.trim() || blockers.value?.some(blocker => pendingResolutions.value[blocker.id]
    || (blocker.status === 'OPEN' && resolutions.value[blocker.id]?.trim())),
))
let refreshQueued = false
async function load() {
  refreshQueued = false
  const items = await request<Blocker[]>(`${props.path}/blockers`)
  if (refreshQueued) return
  blockers.value = items
  readError.value = ''
}
function checkAccess(failure: unknown) {
  if (failure instanceof ApiError && (failure.status === 403 || failure.status === 404)) emit('checkAccess')
}
async function run(operation: () => Promise<void>, reading = false) {
  if (busy.value) return
  busy.value = true
  if (!reading) error.value = ''
  try { await operation() } catch (failure) {
    if (failure instanceof ApiError && failure.status === 401) emit('sessionExpired')
    else {
      const feedback = reading ? readError : error
      feedback.value = describeApiError(failure, reading ? '暂时无法读取阻碍，请重试' : '暂时无法处理任务阻碍，请重试')
      checkAccess(failure)
      if (!reading && failure instanceof ApiError && failure.status === 409) {
        conflict.value = false
        try {
          const [task] = await Promise.all([request<Task>(props.path), load()])
          emit('updated', task)
          conflict.value = true
        } catch (refreshFailure) {
          if (refreshFailure instanceof ApiError && refreshFailure.status === 401) emit('sessionExpired')
          else checkAccess(refreshFailure)
        }
      }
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
function outcomeUnknown(failure: unknown) {
  return !(failure instanceof ApiError) || failure.status >= 500 || failure.code === undefined
}
function add() {
  return run(async () => {
    const text = reason.value.trim()
    const retry = pendingAdd?.reason === text ? pendingAdd : undefined
    const body: AddBlocker = retry ?? { expectedVersion: props.task.version, reason: text, severity: 'HARD' }
    try {
      const { blocker } = await command<{ blocker: Blocker }>(`${props.path}/blockers`, body)
      if (retry) refreshQueued = true
      if (blockers.value && !blockers.value.some(item => item.id === blocker.id)) {
        blockers.value = [blocker, ...blockers.value]
      }
    } catch (failure) {
      pendingAdd = outcomeUnknown(failure) ? body : undefined
      throw failure
    }
    pendingAdd = undefined
    reason.value = ''; conflict.value = false
    emit('updated')
  })
}
function resolve(blocker: Blocker) {
  return run(async () => {
    const pending = pendingResolutions.value[blocker.id]
    const text = blocker.status === 'RESOLVED' ? pending?.resolution : resolutions.value[blocker.id]?.trim()
    if (!text) return
    const retry = pending?.resolution === text ? pending : undefined
    const body = retry ?? {
      expectedTaskVersion: props.task.version, expectedVersion: blocker.version, resolution: text,
    }
    const row = document.getElementById(`blocker-${blocker.id}`)
    const hadFocus = row?.contains(document.activeElement)
    try {
      const { blocker: updated } = await command<{ blocker: Blocker }>(`${props.path}/blockers/${blocker.id}/resolve`, body)
      if (retry) refreshQueued = true
      blockers.value = blockers.value?.map(item => item.id === updated.id && item.version < updated.version ? updated : item)
    } catch (failure) {
      if (outcomeUnknown(failure)) pendingResolutions.value[blocker.id] = body
      else delete pendingResolutions.value[blocker.id]
      throw failure
    }
    delete pendingResolutions.value[blocker.id]
    delete resolutions.value[blocker.id]; conflict.value = false
    emit('updated')
    await nextTick()
    if (hadFocus && document.activeElement === document.body) row?.focus()
  })
}
watch([() => props.task.id, () => props.task.version], () => {
  if (busy.value) refreshQueued = true
  else void run(load, true)
}, { immediate: true })
watch(blockers, (items) => { if (items) emit('count', items.filter((item) => item.status === 'OPEN').length) })
watch(dirty, (value) => emit('draftChange', value), { immediate: true })
onUnmounted(() => emit('draftChange', false))
</script>

<template>
  <section id="task-blockers" ref="section" class="blockers" tabindex="-1" aria-labelledby="blockers-title">
    <h4 id="blockers-title">任务阻碍</h4>
    <p>未解决的硬阻碍会阻止提交和确认通过。</p>
    <p v-if="error" role="alert" class="error">{{ error }}</p>
    <p v-if="conflict">阻碍列表已刷新，输入已保留。请核对最新状态后重试。</p>
    <div v-if="readError">
      <p role="alert" class="error">{{ readError }}</p>
      <button type="button" :disabled="busy" @click="retryRead">重试读取阻碍</button>
    </div>
    <p v-else-if="!blockers" role="status">正在读取阻碍…</p>
    <p v-else-if="!blockers.length">暂无阻碍。</p>
    <ul v-if="blockers?.length">
      <li v-for="blocker in blockers" :key="blocker.id" :id="`blocker-${blocker.id}`" tabindex="-1">
        {{ blocker.reason }} · {{ blocker.status === 'OPEN' ? '未解决' : '已解决' }}
        <p v-if="blocker.resolution">解决说明：{{ blocker.resolution }}</p>
        <form v-if="blocker.status === 'OPEN' && task.allowedActions.includes('MANAGE_BLOCKERS')" @submit.prevent="resolve(blocker)">
          <label>解决说明 <input v-model="resolutions[blocker.id]" maxlength="500" required></label>
          <button :disabled="busy || disabled || !resolutions[blocker.id]?.trim()">解决阻碍</button>
        </form>
        <button v-else-if="pendingResolutions[blocker.id] && task.allowedActions.includes('MANAGE_BLOCKERS')"
          type="button" :disabled="busy || disabled" @click="resolve(blocker)">确认解决请求结果</button>
      </li>
    </ul>
    <form v-if="task.allowedActions.includes('MANAGE_BLOCKERS')" @submit.prevent="add">
      <label>阻碍原因 <input v-model="reason" maxlength="500" required></label>
      <button :disabled="busy || disabled || !reason.trim()">登记硬阻碍</button>
    </form>
  </section>
</template>
<style scoped>
.blockers { margin-block: 1rem; padding-top: .75rem; border-top: 1px solid #dce3ec; }
form, label { display: grid; gap: .5rem; } form { max-width: 36rem; margin-block: .5rem; }
button, input { font: inherit; padding: .45rem .65rem; } button { justify-self: start; }
.error { color: #a52832; }
</style>
