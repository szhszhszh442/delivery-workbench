<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { generationStatuses, type AiDraft, type Generation, type HandoverDraft, type PublishedNote,
  type SourceSelection, type TaskDraft } from '../api/ai'
import { ApiError, request } from '@/shared/api/http'
import { createCommandSender } from '@/shared/api/commands'
import type { Task } from '../api/tasks'
import AiDraftEditor from './AiDraftEditor.vue'
import AiHandoverEditor from './AiHandoverEditor.vue'
import DocumentRevisionPicker from './DocumentRevisionPicker.vue'
import HandoverSourcePicker from './HandoverSourcePicker.vue'

const props = defineProps<{ projectId: string; userId: string; canWrite: boolean;
  targetTask?: Pick<Task, 'id' | 'title' | 'version'> }>()
const emit = defineEmits<{ sessionExpired: []; checkAccess: []; openTask: [id: string]; adopted: [];
  published: [note: PublishedNote]; refreshTask: [] }>()
const path = `/projects/${props.projectId}/ai`
const handover = Boolean(props.targetTask)
const storageKey = handover
  ? `workbench:handover:${props.userId}:${props.projectId}:${props.targetTask?.id}`
  : `workbench:task-draft:${props.userId}:${props.projectId}`
const headingId = handover ? `ai-handover-${props.targetTask?.id}` : 'ai-task-draft-title'
const command = createCommandSender()
const sources = ref(handover ? [] : [newSource()])
const instructions = ref('')
const generation = ref<Generation>()
const taskDraft = ref<TaskDraft>()
const handoverDraft = ref<HandoverDraft>()
const busy = ref(false)
const error = ref('')
const pending = computed(() => generation.value?.status === 'PENDING' || generation.value?.status === 'RUNNING')
const retryable = computed(() => ['FAILED', 'CANCELLED', 'TIMED_OUT', 'OUTCOME_UNKNOWN'].includes(generation.value?.status ?? ''))
const sourceComplete = computed(() => sources.value.every(source => source.objectId && source.version))
let timer: ReturnType<typeof setTimeout> | undefined
let mounted = true

function newSource(): SourceSelection & { key: string } {
  return { key: crypto.randomUUID(), type: 'DOCUMENT', objectId: '', version: '' }
}

function selections(): SourceSelection[] {
  return sources.value.map(({ type, objectId, version }) => ({ type, objectId, version }))
}

function remember(id: string) {
  sessionStorage.setItem(storageKey, id)
}

async function apply(value: Generation) {
  if (!mounted) return
  generation.value = value
  remember(value.generationId)
  if (!value.draftId) {
    taskDraft.value = undefined
    handoverDraft.value = undefined
  } else if (value.draftId !== (taskDraft.value ?? handoverDraft.value)?.id) {
    const draft = await request<AiDraft>(`${path}/drafts/${value.draftId}`)
    if (!mounted) return
    if (draft.kind === 'TASK_BREAKDOWN') taskDraft.value = draft
    else handoverDraft.value = draft
  }
}

function schedule() {
  clearTimeout(timer)
  if (mounted && pending.value && !error.value) timer = setTimeout(() => { void refresh() }, 1800)
}

async function run(operation: () => Promise<void>) {
  if (!mounted || busy.value) return
  clearTimeout(timer)
  busy.value = true
  error.value = ''
  try {
    await operation()
  } catch (failure) {
    if (failure instanceof ApiError && failure.status === 401) emit('sessionExpired')
    else error.value = failure instanceof ApiError ? failure.message : '暂时无法读取草案，请重试'
  } finally {
    busy.value = false
    schedule()
  }
}

function read(id: string) {
  return run(async () => apply(await request<Generation>(`${path}/generations/${id}`)))
}

function refresh() {
  return read(generation.value?.generationId ?? sessionStorage.getItem(storageKey) ?? '')
}

function generate() {
  return run(async () => apply(await command<Generation>(`${path}/generations`, {
    kind: handover ? 'HANDOVER' : 'TASK_BREAKDOWN', instructions: instructions.value.trim(), sources: selections(),
    ...(props.targetTask ? { targetTaskId: props.targetTask.id, targetTaskVersion: props.targetTask.version } : {}),
  })))
}

function cancel() {
  const current = generation.value
  if (current) return run(async () => apply(await command<Generation>(`${path}/generations/${current.generationId}/cancel`, {
    attemptId: current.attemptId,
  })))
}

function retry() {
  const current = generation.value
  if (current) return run(async () => apply(await command<Generation>(`${path}/generations/${current.generationId}/retry`, {
    expectedVersion: current.version, sources: selections(),
    ...(props.targetTask ? { targetTaskVersion: props.targetTask.version } : {}),
  })))
}

onMounted(() => {
  const previous = sessionStorage.getItem(storageKey)
  if (previous) void read(previous)
})
onUnmounted(() => {
  mounted = false
  clearTimeout(timer)
})
</script>

<template>
  <section class="ai-task-draft" :aria-labelledby="headingId">
    <h3 :id="headingId">{{ handover ? 'AI 接手说明' : 'AI 任务草案' }}</h3>
    <form v-if="canWrite" class="generation-form" @submit.prevent="generate">
      <div v-if="targetTask" class="actions">
        <span>任务依据 · {{ targetTask.title }} · 版本 {{ targetTask.version }}</span>
        <button type="button" :disabled="pending || busy" @click="emit('refreshTask')">刷新任务版本</button>
      </div>
      <fieldset v-for="(source, index) in sources" :key="source.key" :disabled="pending || busy">
        <legend>来源 {{ index + 1 }}</legend>
        <label v-if="targetTask">来源类型
          <select v-model="source.type" @change="source.objectId = ''; source.version = ''">
            <option value="DOCUMENT">项目文档</option>
            <option value="COMMENT">任务评论</option>
            <option value="ACTIVITY">任务活动</option>
          </select>
        </label>
        <DocumentRevisionPicker v-if="source.type === 'DOCUMENT'" v-model="source.version" :project-id="projectId" :disabled="pending || busy"
          @document-selected="source.objectId = $event" @check-access="emit('checkAccess')"
          @session-expired="emit('sessionExpired')" />
        <HandoverSourcePicker v-else-if="targetTask" :key="source.type" :type="source.type" :project-id="projectId"
          :task-id="targetTask.id" :object-id="source.objectId" :version="source.version"
          @selected="source.objectId = $event.objectId; source.version = $event.version"
          @check-access="emit('checkAccess')" @session-expired="emit('sessionExpired')" />
        <button v-if="handover || sources.length > 1" type="button" @click="sources.splice(index, 1)">移除来源</button>
      </fieldset>
      <button type="button" :disabled="pending || busy || sources.length >= (handover ? 19 : 20)" @click="sources.push(newSource())">
        {{ handover ? '添加来源' : '添加文档来源' }}
      </button>
      <label>补充要求 <textarea v-model="instructions" rows="2" maxlength="4000" :disabled="pending || busy"></textarea></label>
      <div class="actions">
        <button :disabled="pending || busy || !sourceComplete">{{ handover ? '生成接手说明' : '生成任务草案' }}</button>
        <button v-if="retryable" type="button" :disabled="busy || !sourceComplete" @click="retry">使用所选来源重试</button>
      </div>
    </form>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <div v-if="generation" class="actions">
      <span role="status">{{ generationStatuses[generation.status] }}</span>
      <button type="button" :disabled="busy" @click="refresh">刷新生成状态</button>
      <button v-if="canWrite && pending" type="button" :disabled="busy" @click="cancel">取消生成</button>
    </div>
    <button v-else-if="error && !canWrite" type="button" :disabled="busy" @click="refresh">刷新生成状态</button>
    <p v-if="generation?.error" class="error" role="alert">{{ generation.error.message }}</p>
    <AiDraftEditor v-if="taskDraft" :key="taskDraft.id" v-model="taskDraft" :project-id="projectId" :can-write="canWrite"
      @open-task="emit('openTask', $event)" @adopted="emit('adopted')" @session-expired="emit('sessionExpired')" />
    <AiHandoverEditor v-if="handoverDraft" :key="handoverDraft.id" v-model="handoverDraft" :project-id="projectId"
      :can-write="canWrite" @published="emit('published', $event)" @session-expired="emit('sessionExpired')" />
  </section>
</template>

<style scoped>
.ai-task-draft { border-block: 1px solid #dce3ec; margin-block: 1rem; padding-block: 1rem; }
.generation-form, label, fieldset { display: grid; gap: .5rem; }
.generation-form { max-width: 38rem; }
.actions { display: flex; align-items: center; flex-wrap: wrap; gap: .5rem; margin-block: .6rem; }
button, textarea { font: inherit; padding: .45rem .65rem; }
button { justify-self: start; }
.error { color: #a52832; }
</style>
