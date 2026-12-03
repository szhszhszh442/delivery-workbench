<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ApiError, describeApiError, request } from '@/shared/api/http'
import { createCommandSender } from '@/shared/api/commands'
import type { Task } from '../api/tasks'

const props = defineProps<{ task: Task; path: string; disabled: boolean }>()
const emit = defineEmits<{ updated: [task: Task]; sessionExpired: []; checkAccess: []; draftChange: [dirty: boolean] }>()
const command = createCommandSender()
const draft = ref('')
const baseVersion = ref<number>()
const loading = ref(false)
const needsReload = ref(false)
const error = ref('')
const canEdit = computed(() => props.task.allowedActions.includes('EDIT_EXECUTION_NOTES'))
const stale = computed(() => needsReload.value || baseVersion.value !== props.task.version)
const blocked = computed(() => loading.value || props.disabled)
watch(() => canEdit.value && baseVersion.value !== undefined && draft.value !== props.task.executionNotes,
  (dirty) => emit('draftChange', dirty), { immediate: true })

function start() {
  draft.value = props.task.executionNotes
  useCurrentVersion()
}

function useCurrentVersion() {
  baseVersion.value = props.task.version
  error.value = ''
}

function close() {
  baseVersion.value = undefined
  needsReload.value = false
  error.value = ''
}

async function run(action: () => Promise<void>) {
  if (blocked.value) return
  loading.value = true
  error.value = ''
  try {
    await action()
  } catch (failure) {
    if (failure instanceof ApiError && failure.status === 401) {
      emit('sessionExpired')
    } else {
      needsReload.value ||= failure instanceof ApiError && failure.status === 409
      error.value = describeApiError(failure, '暂时无法处理执行说明，请重试')
      if (failure instanceof ApiError && (failure.status === 403 || failure.status === 404)) emit('checkAccess')
    }
  } finally {
    loading.value = false
  }
}

function reload() {
  return run(async () => {
    const current = await request<Task>(props.path)
    emit('updated', current)
    needsReload.value = false
  })
}

function save() {
  if (stale.value || !canEdit.value) return
  return run(async () => {
    const task = await command<Task>(`${props.path}/execution-notes`, {
      expectedVersion: baseVersion.value, executionNotes: draft.value,
    }, 'PATCH')
    emit('updated', task)
    close()
  })
}
</script>

<template>
  <section aria-labelledby="execution-notes-title" class="notes">
    <div class="actions">
      <h4 id="execution-notes-title">执行说明</h4>
      <button v-if="canEdit && baseVersion === undefined" type="button" :disabled="blocked" @click="start">编辑执行说明</button>
    </div>
    <p v-if="task.executionNotes" class="body">{{ task.executionNotes }}</p>
    <p v-else>暂无执行说明。</p>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <form v-if="canEdit && baseVersion !== undefined" @submit.prevent="save">
      <label for="execution-notes-draft">执行说明稿</label>
      <textarea id="execution-notes-draft" v-model="draft" rows="5" maxlength="60000" :disabled="blocked"></textarea>
      <p v-if="stale" role="status">草稿已保留。请核对当前说明，再采用当前版本。</p>
      <div class="actions">
        <button v-if="needsReload" type="button" :disabled="blocked" @click="reload">载入最新说明</button>
        <button v-else-if="stale" type="button" :disabled="blocked" @click="useCurrentVersion">采用当前版本</button>
        <button :disabled="blocked || stale">保存执行说明</button>
        <button type="button" :disabled="blocked" @click="close">收起</button>
      </div>
    </form>
  </section>
</template>

<style scoped>
.notes { margin-block: 1rem; padding-top: 0.75rem; border-top: 1px solid #dce3ec; }
.actions { display: flex; flex-wrap: wrap; align-items: center; gap: 0.55rem; }
h4 { margin: 0; }
.body { white-space: pre-wrap; overflow-wrap: anywhere; }
form { display: grid; gap: 0.55rem; max-width: 42rem; }
form p { margin: 0; }
button, textarea { font: inherit; padding: 0.45rem 0.65rem; }
.error { color: #a52832; }
</style>
