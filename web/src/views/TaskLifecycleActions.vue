<script setup lang="ts">
import { computed, ref } from 'vue'
import { ApiError } from '@/shared/api/http'
import { createCommandSender } from '@/shared/api/commands'
import { taskStatusNames, type Task, type TaskStatus } from '../api/tasks'

const props = defineProps<{ task: Task; path: string; disabled: boolean }>()
const emit = defineEmits<{ updated: []; sessionExpired: []; open: [id: string] }>()
const command = createCommandSender()
const reason = ref('')
const cancelChildren = ref(false)
const busy = ref(false)
const error = ref('')
const blockingChildren = ref<{ objectId: string; title: string; status: TaskStatus }[]>([])

const action = computed(() => {
  const allowed = props.task.allowedActions
  if (allowed.includes('CANCEL')) return { path: 'cancel', label: '取消任务' }
  if (allowed.includes('REOPEN')) return { path: 'reopen', label: '重新打开任务' }
  if (allowed.includes('RESTORE')) return { path: 'restore', label: '恢复已取消任务' }
})

async function changeStatus() {
  const current = action.value
  if (!current || busy.value || props.disabled) return
  busy.value = true
  error.value = ''
  blockingChildren.value = []
  try {
    await command(`${props.path}/${current.path}`, {
      expectedVersion: props.task.version,
      reason: reason.value.trim(),
      ...(current.path === 'cancel' && cancelChildren.value ? { childPolicy: 'CANCEL_ACTIVE' } : {}),
    })
    reason.value = ''
    cancelChildren.value = false
    emit('updated')
  } catch (failure) {
    if (failure instanceof ApiError && failure.status === 401) {
      emit('sessionExpired')
    } else {
      error.value = failure instanceof ApiError ? failure.message : '暂时无法修改任务状态，请重试'
      const violations = failure instanceof ApiError ? failure.details?.violations : undefined
      if (Array.isArray(violations)) {
        blockingChildren.value = violations.filter(item => item?.reason === 'CHILD_ACTIVE')
      }
      if (failure instanceof ApiError && failure.status === 409) emit('updated')
    }
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <section v-if="action" class="lifecycle" aria-labelledby="lifecycle-title">
    <h4 id="lifecycle-title">任务状态管理</h4>
    <p v-if="error" role="alert" class="error">{{ error }}</p>
    <ul v-if="blockingChildren.length">
      <li v-for="child in blockingChildren" :key="child.objectId">
        <button type="button" @click="emit('open', child.objectId)">{{ child.title }}</button>
        · {{ taskStatusNames[child.status] }}
      </li>
    </ul>
    <form @submit.prevent="changeStatus">
      <p v-if="action.path === 'cancel' && task.status === 'IN_REVIEW'">取消后，本轮待确认成果将失效。</p>
      <label>{{ action.label }}原因 <input v-model="reason" maxlength="500" required></label>
      <label v-if="action.path === 'cancel' && !task.parentTaskId" class="checkbox">
        <input v-model="cancelChildren" type="checkbox"> 同时取消仍在推进的子任务
      </label>
      <button :disabled="busy || disabled || !reason.trim()">{{ action.label }}</button>
    </form>
  </section>
</template>

<style scoped>
.lifecycle { margin-block: 1rem; }
form, label { display: grid; gap: .5rem; }
form { max-width: 36rem; }
.checkbox { display: flex; align-items: center; }
button, input { font: inherit; padding: .45rem .65rem; }
button { justify-self: start; }
.error { color: #a52832; }
</style>
