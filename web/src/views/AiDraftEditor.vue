<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { draftErrorMessage, type AdoptionMapping, type DraftContent, type DraftSource, type TaskDraft } from '../api/ai'
import { ApiError, request } from '@/shared/api/http'
import { createCommandSender } from '@/shared/api/commands'
import { documentsPath, type Revision } from '../api/documents'
import type { Task } from '../api/tasks'
import TaskScopeFields from './TaskScopeFields.vue'

interface EditableItem {
  key: string
  itemKey?: string
  clientKey?: string
  parentKey: string | null
  content: DraftContent
  sourceRefs: string[]
}

const props = defineProps<{ projectId: string; canWrite: boolean }>()
const draft = defineModel<TaskDraft>({ required: true })
const emit = defineEmits<{ sessionExpired: []; openTask: [id: string]; adopted: [] }>()
const command = createCommandSender()
const items = ref<EditableItem[]>([])
const baseline = ref('')
const selectedKey = ref('')
const chosen = ref<string[]>([])
const parentVersions = ref<Record<string, number>>({})
const busy = ref(false)
const error = ref('')
const preview = ref<Revision>()
const dirty = computed(() => JSON.stringify(items.value) !== baseline.value)
const selected = computed(() => items.value.find(item => item.key === selectedKey.value))
const adopted = computed(() => draft.value.items.filter(item => item.status === 'ADOPTED'))
const editable = computed(() => props.canWrite && ['OPEN', 'PARTIALLY_ADOPTED'].includes(draft.value.status))
const parents = computed(() => [
  ...items.value.filter(item => item.parentKey === null && item.key !== selectedKey.value)
    .map(item => ({ key: item.key, title: item.content.title })),
  ...adopted.value.filter(item => item.parentItemKey === null)
    .map(item => ({ key: item.itemKey, title: item.content.title })),
])
const hasChildren = computed(() => items.value.some(item => item.parentKey === selectedKey.value))
const path = computed(() => `/projects/${props.projectId}/ai/drafts/${draft.value.id}`)

function applyDraft(value: TaskDraft) {
  items.value = value.items.filter(item => item.status === 'AVAILABLE').map(item => ({
    key: item.itemKey,
    itemKey: item.itemKey,
    parentKey: item.parentItemKey,
    content: JSON.parse(JSON.stringify(item.content)) as DraftContent,
    sourceRefs: [...item.sourceRefs],
  }))
  baseline.value = JSON.stringify(items.value)
  if (!items.value.some(item => item.key === selectedKey.value)) selectedKey.value = items.value[0]?.key ?? ''
  chosen.value = chosen.value.filter(key => items.value.some(item => item.itemKey === key))
  void refreshParentVersions(value)
}

async function refreshParentVersions(value: TaskDraft) {
  parentVersions.value = {}
  const matches = await Promise.allSettled(value.mappings.map(async mapping => {
    const task = await request<Task>(`/projects/${props.projectId}/tasks/${mapping.taskId}`)
    return [mapping.taskId, task.version] as const
  }))
  if (draft.value !== value) return
  parentVersions.value = Object.fromEntries(matches.flatMap(match => match.status === 'fulfilled' ? [match.value] : []))
}

function addItem() {
  const key = crypto.randomUUID()
  items.value.push({ key, clientKey: key, parentKey: null, sourceRefs: [],
    content: { title: '', goal: '', expectedOutcome: '', acceptanceCriteria: [], openQuestions: [], assumptions: [] } })
  selectedKey.value = key
}

function removeItem() {
  const key = selectedKey.value
  items.value = items.value.filter(item => item.key !== key)
  for (const child of items.value) {
    if (child.parentKey === key) child.parentKey = null
  }
  chosen.value = chosen.value.filter(itemKey => itemKey !== key)
  selectedKey.value = items.value[0]?.key ?? ''
}

async function run(operation: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    await operation()
  } catch (failure) {
    if (failure instanceof ApiError && failure.status === 401) {
      emit('sessionExpired')
    } else if (failure instanceof ApiError) {
      error.value = draftErrorMessage(failure, draft.value.sources)
    } else {
      error.value = '暂时无法处理草案，请重试'
    }
  } finally {
    busy.value = false
  }
}

function reload() {
  return run(async () => { draft.value = await request<TaskDraft>(path.value) })
}

function save() {
  return run(async () => {
    draft.value = await command<TaskDraft>(path.value, {
      expectedVersion: draft.value.version,
      items: items.value.map(({ itemKey, clientKey, parentKey, content, sourceRefs }) => ({
        itemKey, clientKey, parentKey, sourceRefs,
        content: { ...content, title: content.title.trim(),
          acceptanceCriteria: content.acceptanceCriteria.filter(item => item.text.trim()),
          openQuestions: content.openQuestions.filter(item => item.text.trim()) },
      })),
    }, 'PATCH')
  })
}

function adopt() {
  return run(async () => {
    const expectedParentVersions: Record<string, number> = {}
    for (const item of items.value.filter(item => item.itemKey && chosen.value.includes(item.itemKey))) {
      if (!item.parentKey || chosen.value.includes(item.parentKey)) continue
      const parent = draft.value.mappings.find(mapping => mapping.itemKey === item.parentKey)
      if (!parent) {
        error.value = '请一并选中尚未采纳的父任务。'
        return
      }
      const version = parentVersions.value[parent.taskId]
      if (version === undefined) {
        error.value = '无法取得已采纳父任务的版本，请刷新草案后核对。'
        return
      }
      expectedParentVersions[parent.taskId] = version
    }
    await command<{ mappings: AdoptionMapping[] }>(`${path.value}/adopt-tasks`, {
      expectedVersion: draft.value.version, itemKeys: chosen.value, expectedParentVersions,
    })
    emit('adopted')
    chosen.value = []
    draft.value = await request<TaskDraft>(path.value)
  })
}

function discard() {
  return run(async () => {
    draft.value = await command<TaskDraft>(`${path.value}/discard`, { expectedVersion: draft.value.version })
  })
}

function openSource(source: DraftSource) {
  return run(async () => {
    preview.value = await request<Revision>(`${documentsPath(props.projectId)}/${source.objectId}/revisions/${source.version}`)
  })
}

watch(() => draft.value, applyDraft, { immediate: true })
</script>

<template>
  <section class="draft-editor" aria-labelledby="task-suggestions-title">
    <div class="actions">
      <h4 id="task-suggestions-title">任务建议</h4>
      <button type="button" :disabled="busy" @click="reload">{{ dirty ? '放弃本地修改并刷新' : '刷新草案' }}</button>
      <span v-if="dirty">有未保存修改</span>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="draft.status === 'DISCARDED'">剩余草案已放弃。</p>
    <ul v-if="draft.warnings.length || draft.questions.length">
      <li v-for="warning in draft.warnings" :key="`${warning.code}-${warning.message}`">{{ warning.message }}</li>
      <li v-for="question in draft.questions" :key="question.text">{{ question.text }}</li>
    </ul>
    <details v-if="draft.sources.length">
      <summary>生成依据</summary>
      <ul>
        <li v-for="source in draft.sources" :key="source.ref">
          <button type="button" :disabled="busy" @click="openSource(source)">{{ source.title || source.ref }}</button>
          <p>{{ source.excerpt }}</p>
        </li>
      </ul>
      <article v-if="preview">
        <h5>{{ preview.title }} · v{{ preview.revisionNo }}</h5>
        <pre>{{ preview.contentMarkdown }}</pre>
      </article>
    </details>
    <ul v-if="items.length" class="draft-items">
      <li v-for="item in items" :key="item.key" class="actions">
        <label v-if="editable && item.itemKey" class="inline-label">
          <input v-model="chosen" type="checkbox" :value="item.itemKey" :disabled="busy" />
          采纳 {{ item.content.title || '未命名任务' }}
        </label>
        <button type="button" :aria-pressed="selectedKey === item.key" @click="selectedKey = item.key">
          {{ item.content.title || '未命名任务' }}
        </button>
        <span v-if="draft.items.some(saved => saved.itemKey === item.itemKey && saved.humanModified)">已人工修改</span>
      </li>
    </ul>
    <form class="draft-form" @submit.prevent="save">
      <fieldset v-if="selected" :disabled="!editable || busy">
        <legend>{{ selected.content.title || '编辑建议' }}</legend>
        <TaskScopeFields v-model="selected.content" :entry-limit="500" />
        <label>父项
          <select v-model="selected.parentKey" :disabled="hasChildren">
            <option :value="null">无</option>
            <option v-for="parent in parents" :key="parent.key" :value="parent.key">{{ parent.title || '未命名任务' }}</option>
          </select>
        </label>
        <p v-for="assumption in selected.content.assumptions" :key="assumption.text">待核实假设 · {{ assumption.text }}</p>
        <fieldset v-if="draft.sources.length">
          <legend>此项来源</legend>
          <label v-for="source in draft.sources" :key="source.ref" class="inline-label">
            <input v-model="selected.sourceRefs" type="checkbox" :value="source.ref" />{{ source.title || source.ref }}
          </label>
        </fieldset>
        <button v-if="editable" type="button" @click="removeItem">移除建议</button>
      </fieldset>
      <div v-if="editable" class="actions">
        <button type="button" :disabled="busy || items.length + adopted.length >= 20" @click="addItem">添加任务建议</button>
        <button :disabled="busy || !dirty || items.some(item => !item.content.title.trim())">保存草案</button>
        <button type="button" :disabled="busy || dirty || !chosen.length" @click="adopt">采纳所选任务</button>
        <button type="button" :disabled="busy || dirty" @click="discard">放弃剩余草案</button>
      </div>
    </form>
    <ul v-if="draft.mappings.length">
      <li v-for="mapping in draft.mappings" :key="mapping.itemKey">
        已创建
        <button type="button" @click="emit('openTask', mapping.taskId)">
          {{ draft.items.find(item => item.itemKey === mapping.itemKey)?.content.title || `任务 ${mapping.taskId}` }}
        </button>
        <span v-if="parentVersions[mapping.taskId]"> · 版本 {{ parentVersions[mapping.taskId] }}</span>
      </li>
    </ul>
  </section>
</template>

<style scoped>
.draft-editor { margin-block: 1rem; }
.actions, .inline-label { display: flex; align-items: center; flex-wrap: wrap; gap: .5rem; }
.draft-items { padding-inline-start: 0; list-style: none; }
.draft-items li { margin-block: .4rem; }
.draft-form, .draft-form fieldset, .draft-form label:not(.inline-label) { display: grid; gap: .5rem; }
.draft-form { max-width: 42rem; }
fieldset { min-width: 0; }
button, select { font: inherit; padding: .4rem .6rem; }
button { justify-self: start; }
pre { white-space: pre-wrap; }
.error { color: #a52832; }
</style>
