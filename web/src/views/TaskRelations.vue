<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ApiError, request } from '@/shared/api/http'
import { createCommandSender } from '@/shared/api/commands'
import { list } from '../api/directory'
import { taskStatusNames, type Task, type TaskSummary, type TaskStatus } from '../api/tasks'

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

const props = defineProps<{ task: Task; path: string; disabled: boolean }>()
const emit = defineEmits<{ open: [id: string]; updated: []; sessionExpired: [] }>()
const command = createCommandSender()
const children = ref<TaskSummary[]>([])
const parent = ref<Task>()
const relations = ref<Relation[]>([])
const candidates = ref<TaskSummary[]>([])
const otherId = ref('')
const reason = ref('')
const removeReason = ref('')
const exclusionReason = ref('')
const busy = ref(false)
const error = ref('')
const conflict = ref(false)
const incoming = computed(() => relations.value.filter(relation => relation.toTaskId === props.task.id))
const outgoing = computed(() => relations.value.filter(relation => relation.fromTaskId === props.task.id))

async function load() {
  const results = await Promise.allSettled([
    list<TaskSummary>(`${props.path}?parentTaskId=${props.task.id}`).then(value => { children.value = value }),
    request<Relation[]>(`${props.path}/${props.task.id}/relations`).then(value => { relations.value = value }),
    (props.task.allowedActions.includes('EDIT_RELATIONS') ? list<TaskSummary>(props.path) : Promise.resolve([]))
      .then(value => { candidates.value = value.filter(item => item.id !== props.task.id && item.status !== 'IN_REVIEW') }),
    (props.task.parentTaskId ? request<Task>(`${props.path}/${props.task.parentTaskId}`) : Promise.resolve(undefined))
      .then(value => { parent.value = value }),
  ])
  const failure = results.find(result => result.status === 'rejected')
  if (failure?.status === 'rejected') throw failure.reason
}
async function run(operation: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try { await operation() } catch (failure) {
    if (failure instanceof ApiError && failure.status === 401) emit('sessionExpired')
    else {
      error.value = failure instanceof ApiError ? failure.message : '暂时无法连接后端'
      if (failure instanceof ApiError && failure.status === 409) {
        conflict.value = false
        try {
          await load()
          emit('updated')
          conflict.value = true
        } catch {
          // Keep the draft and the original error when a refresh fails.
        }
      }
    }
  } finally { busy.value = false }
}
function add() {
  return run(async () => {
    const other = candidates.value.find((item) => item.id === otherId.value)
    if (!other) return
    await command(`${props.path}/${props.task.id}/relations`, {
      expectedVersion: props.task.version, otherTaskId: other.id, expectedOtherVersion: other.version,
      kind: 'PRECEDES', direction: 'INCOMING', reason: reason.value.trim(),
    })
    otherId.value = ''; reason.value = ''; conflict.value = false
    await load(); emit('updated')
  })
}
function remove(relation: Relation) {
  return run(async () => {
    const otherVersion = relation.fromTaskId === props.task.id ? relation.toVersion : relation.fromVersion
    await command(`${props.path}/${props.task.id}/relations/${relation.id}`, {
      expectedVersion: props.task.version, expectedOtherVersion: otherVersion, reason: removeReason.value.trim(),
    }, 'DELETE')
    removeReason.value = ''; conflict.value = false
    await load(); emit('updated')
  })
}

function excludeFromParent() {
  if (!parent.value) return
  const expectedParentVersion = parent.value.version
  return run(async () => {
    await command(`${props.path}/${props.task.id}/exclude-from-parent`, {
      expectedVersion: props.task.version,
      expectedParentVersion,
      reason: exclusionReason.value.trim(),
    })
    exclusionReason.value = ''
    await load()
    emit('updated')
  })
}
watch(() => [props.task.id, props.task.version], () => { void run(load) }, { immediate: true })
</script>

<template>
  <section class="relations">
    <h4>任务关系</h4>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="conflict">任务关系已刷新，输入已保留。请核对最新版本后重试。</p>
    <p v-if="parent">父任务：<button type="button" @click="emit('open', parent.id)">{{ parent.title }}</button> · {{ taskStatusNames[parent.status] }}</p>
    <p v-if="task.parentExclusionReason">已排除出父任务范围 · {{ task.parentExclusionReason }}</p>
    <form v-if="parent && task.allowedActions.includes('EXCLUDE_FROM_PARENT')" @submit.prevent="excludeFromParent">
      <label>排除原因 <input v-model="exclusionReason" maxlength="500" required></label>
      <button :disabled="busy || disabled || !exclusionReason.trim()">从父任务范围排除</button>
    </form>
    <p>直接子任务</p>
    <ul v-if="children.length"><li v-for="child in children" :key="child.id">
      <button type="button" @click="emit('open', child.id)">{{ child.title }}</button> · {{ taskStatusNames[child.status] }}
      <span v-if="child.parentExclusionReason"> · 已排除出范围</span>
    </li></ul>
    <p v-else>暂无子任务。</p>
    <p>前置任务（须先完成）</p>
  <ul v-if="incoming.length"><li v-for="relation in incoming" :key="relation.id">
      <button type="button" @click="emit('open', relation.fromTaskId)">{{ relation.fromTitle }}</button> · {{ taskStatusNames[relation.fromStatus] }}
      <span v-if="relation.reason"> · {{ relation.reason }}</span>
      <button v-if="task.allowedActions.includes('EDIT_RELATIONS') && relation.fromStatus !== 'IN_REVIEW'" type="button" :disabled="busy || disabled || !removeReason.trim()" @click="remove(relation)">移除前置</button>
    </li></ul>
    <p v-else>暂无前置任务。</p>
    <p>后续任务（等待本任务完成）</p>
  <ul v-if="outgoing.length"><li v-for="relation in outgoing" :key="relation.id">
      <button type="button" @click="emit('open', relation.toTaskId)">{{ relation.toTitle }}</button> · {{ taskStatusNames[relation.toStatus] }}
    </li></ul>
    <p v-else>暂无后续任务。</p>
    <form v-if="task.allowedActions.includes('EDIT_RELATIONS')" @submit.prevent="add">
      <label>添加前置任务 <select v-model="otherId" required><option value="">选择任务</option>
        <option v-for="candidate in candidates" :key="candidate.id" :value="candidate.id">{{ candidate.title }} · {{ taskStatusNames[candidate.status] }}</option>
      </select></label>
      <label>关系原因 <input v-model="reason" maxlength="500" required></label>
      <button :disabled="busy || disabled || !otherId || !reason.trim()">添加前置</button>
      <label>移除原因 <input v-model="removeReason" maxlength="500"></label>
    </form>
  </section>
</template>
<style scoped>
.relations { margin-block: 1rem; padding-top: .75rem; border-top: 1px solid #dce3ec; }
form, label { display: grid; gap: .5rem; } form { max-width: 36rem; }
button, input, select { font: inherit; padding: .45rem .65rem; } button { justify-self: start; }
.error { color: #a52832; }
</style>
