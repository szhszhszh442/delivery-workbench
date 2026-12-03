<script setup lang="ts">
import { ref, watch } from 'vue'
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

const props = defineProps<{ task: Task; path: string; disabled: boolean }>()
const emit = defineEmits<{ updated: [task?: Task]; sessionExpired: []; checkAccess: []; count: [open: number] }>()
const command = createCommandSender()
const blockers = ref<Blocker[]>([])
const reason = ref('')
const resolutions = ref<Record<string, string>>({})
const busy = ref(false)
const error = ref('')
const conflict = ref(false)
async function load() { blockers.value = await request<Blocker[]>(`${props.path}/blockers`) }
function checkAccess(failure: unknown) {
  if (failure instanceof ApiError && (failure.status === 403 || failure.status === 404)) emit('checkAccess')
}
async function run(operation: () => Promise<void>, resetError = true) {
  if (busy.value) return
  busy.value = true
  if (resetError) error.value = ''
  try { await operation() } catch (failure) {
    if (failure instanceof ApiError && failure.status === 401) emit('sessionExpired')
    else {
      error.value = describeApiError(failure, '暂时无法处理任务阻碍，请重试')
      checkAccess(failure)
      if (failure instanceof ApiError && failure.status === 409) {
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
  } finally { busy.value = false }
}
function add() {
  return run(async () => {
    const { blocker } = await command<{ blocker: Blocker }>(`${props.path}/blockers`, {
      expectedVersion: props.task.version, reason: reason.value.trim(), severity: 'HARD',
    })
    blockers.value = [blocker, ...blockers.value.filter(item => item.id !== blocker.id)]
    reason.value = ''; conflict.value = false
    emit('updated')
  })
}
function resolve(blocker: Blocker) {
  return run(async () => {
    const { blocker: updated } = await command<{ blocker: Blocker }>(`${props.path}/blockers/${blocker.id}/resolve`, {
      expectedTaskVersion: props.task.version, expectedVersion: blocker.version, resolution: resolutions.value[blocker.id]?.trim(),
    })
    blockers.value = blockers.value.map(item => item.id === updated.id ? updated : item)
    delete resolutions.value[blocker.id]; conflict.value = false
    emit('updated')
  })
}
watch(() => [props.task.id, props.task.version], () => { void run(load, false) }, { immediate: true })
watch(blockers, (items) => emit('count', items.filter((item) => item.status === 'OPEN').length), { immediate: true })
</script>

<template>
  <section id="task-blockers" class="blockers" tabindex="-1" aria-labelledby="blockers-title">
    <h4 id="blockers-title">任务阻碍</h4>
    <p>未解决的硬阻碍会阻止提交和确认通过。</p>
    <p v-if="error" role="alert" class="error">{{ error }}</p>
    <p v-if="conflict">阻碍列表已刷新，输入已保留。请核对最新状态后重试。</p>
    <p v-if="!blockers.length">暂无阻碍。</p>
    <ul v-else>
      <li v-for="blocker in blockers" :key="blocker.id" :id="`blocker-${blocker.id}`" tabindex="-1">
        {{ blocker.reason }} · {{ blocker.status === 'OPEN' ? '未解决' : '已解决' }}
        <p v-if="blocker.resolution">解决说明：{{ blocker.resolution }}</p>
        <form v-if="blocker.status === 'OPEN' && task.allowedActions.includes('MANAGE_BLOCKERS')" @submit.prevent="resolve(blocker)">
          <label>解决说明 <input v-model="resolutions[blocker.id]" maxlength="500" required></label>
          <button :disabled="busy || disabled || !resolutions[blocker.id]?.trim()">解决阻碍</button>
        </form>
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
