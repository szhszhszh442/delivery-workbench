<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { draftErrorMessage, handoverBases, handoverSections, handoverSourceBody, handoverSourceTitle,
  type CapturedSource, type HandoverDraft, type HandoverNote, type HandoverPoint, type PublishedNote } from '../api/ai'
import { ApiError, request } from '@/shared/api/http'
import { createCommandSender } from '@/shared/api/commands'
import { documentsPath, type DocumentReference, type ProjectDocument, type Revision } from '../api/documents'

const props = defineProps<{ projectId: string; canWrite: boolean }>()
const draft = defineModel<HandoverDraft>({ required: true })
const emit = defineEmits<{ sessionExpired: []; published: [note: PublishedNote] }>()
const command = createCommandSender()
const path = computed(() => `/projects/${props.projectId}/ai/drafts/${draft.value.id}`)
const note = ref<HandoverNote>()
const busy = ref(false)
const error = ref('')
const sourcePreview = ref<CapturedSource>()
const publishedPreview = ref<Revision>()
const references = ref<DocumentReference[]>([])
const referencesLoading = ref(false)
const referencesLoaded = ref(false)
const destination = ref('')
const targetId = ref('')
const target = ref<ProjectDocument>()
const targetLoading = ref(false)
const targetError = ref('')
const targetConflict = ref(false)
const handoverDocuments = computed(() => [...new Map(references.value.filter(item => item.purpose === 'HANDOVER')
  .map(item => [item.documentId, item])).values()])
let targetRead = 0
const saved = computed(() => draft.value.items[0])
const editable = computed(() => props.canWrite && draft.value.status === 'OPEN')
const dirty = computed(() => JSON.stringify(note.value) !== JSON.stringify(saved.value?.content))
const valid = computed(() => note.value?.title.trim() && note.value.sections.every(section =>
  section.points.every(point => point.text.trim() && validEvidence(point))))
const sourceCaptions = { DOCUMENT: '固定文档版本', COMMENT: '固定评论版本', ACTIVITY: '正式任务活动' }

function validEvidence(point: HandoverPoint) {
  if (point.basis === 'INFERENCE') return true
  if (point.basis === 'STATEMENT') return point.sourceRefs.length > 0
  return draft.value.sources.some(source => source.type !== 'COMMENT' && point.sourceRefs.includes(source.ref))
}

async function run(operation: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    await operation()
  } catch (failure) {
    if (failure instanceof ApiError && failure.status === 401) emit('sessionExpired')
    else error.value = failure instanceof ApiError
      ? draftErrorMessage(failure, draft.value.sources) : '暂时无法处理接手说明，请重试'
  } finally {
    busy.value = false
  }
}

async function fetchDraft() {
  draft.value = await request<HandoverDraft>(path.value)
}

function save() {
  const content = note.value
  if (!content || !valid.value) return
  return run(async () => {
    draft.value = await command<HandoverDraft>(`${path.value}/note`, {
      expectedVersion: draft.value.version, title: content.title.trim(), sections: content.sections,
    }, 'PATCH')
  })
}

function publish() {
  const item = saved.value
  if (!item || dirty.value || !destination.value || (destination.value === 'existing' && (!target.value || targetConflict.value))) return
  return run(async () => {
    let publication: PublishedNote
    try {
      publication = await command<PublishedNote>(`${path.value}/publish-note`, {
        expectedVersion: draft.value.version, itemKey: item.itemKey, title: item.content.title,
        ...(destination.value === 'existing' && target.value ? { documentId: target.value.id,
          expectedDocumentVersion: target.value.version, baseRevisionId: target.value.currentRevision.id } : {}),
      })
    } catch (failure) {
      if (failure instanceof ApiError && failure.code === 'VERSION_CONFLICT' && destination.value === 'existing'
        && failure.details?.resourceType === 'DOCUMENT') {
        targetConflict.value = true
      }
      throw failure
    }
    emit('published', publication)
    await fetchDraft()
  })
}

async function loadReferences() {
  if (referencesLoading.value) return
  referencesLoading.value = true
  try {
    references.value = await request<DocumentReference[]>(`/projects/${props.projectId}/tasks/${draft.value.targetTaskId}/document-references`)
    referencesLoaded.value = true
    targetError.value = ''
  } catch (failure) {
    if (failure instanceof ApiError && failure.status === 401) emit('sessionExpired')
    else targetError.value = failure instanceof ApiError ? failure.message : '无法读取接手说明，请重试'
  } finally { referencesLoading.value = false }
}

async function loadTarget() {
  const id = targetId.value
  const read = ++targetRead
  target.value = undefined
  targetConflict.value = false
  targetError.value = ''
  targetLoading.value = false
  if (!id) return
  targetLoading.value = true
  try {
    const document = await request<ProjectDocument>(`${documentsPath(props.projectId)}/${id}`)
    if (read === targetRead) target.value = document
  } catch (failure) {
    if (read !== targetRead) return
    if (failure instanceof ApiError && failure.status === 401) emit('sessionExpired')
    else targetError.value = failure instanceof ApiError ? failure.message : '无法读取目标版本，请重试'
  } finally {
    if (read === targetRead) targetLoading.value = false
  }
}

watch(targetId, () => { void loadTarget() })
watch(editable, value => { if (value) void loadReferences() }, { immediate: true })

function discard() {
  return run(async () => {
    draft.value = await command<HandoverDraft>(`${path.value}/discard`, { expectedVersion: draft.value.version })
  })
}

function openSource(ref: string) {
  return run(async () => {
    sourcePreview.value = await request<CapturedSource>(`${path.value}/sources/${encodeURIComponent(ref)}`)
  })
}

function openPublished() {
  const publication = draft.value.publishedNote
  if (publication) return run(async () => {
    publishedPreview.value = await request<Revision>(
      `${documentsPath(props.projectId)}/${publication.documentId}/revisions/${publication.documentRevisionId}`)
  })
}

watch(saved, item => {
  note.value = item && JSON.parse(JSON.stringify(item.content)) as HandoverNote
}, { immediate: true })
</script>

<template>
  <section v-if="note" class="handover-note" :aria-labelledby="`note-${draft.id}`">
    <div class="actions">
      <h4 :id="`note-${draft.id}`">接手说明草案</h4>
      <button type="button" :disabled="busy" @click="run(fetchDraft)">
        {{ dirty ? '放弃本地修改并刷新' : '刷新草案' }}
      </button>
      <span v-if="saved?.humanModified">已人工修改</span>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="draft.status === 'DISCARDED'">草案已放弃。</p>
    <p v-else-if="draft.publishedNote" role="status">接手说明已发布。</p>
    <ul v-if="draft.warnings.length">
      <li v-for="warning in draft.warnings" :key="`${warning.code}-${warning.message}`">{{ warning.message }}</li>
    </ul>
    <details>
      <summary>生成依据</summary>
      <ul>
        <li v-for="source in draft.sources" :key="source.ref">
          <span>〔{{ source.ref }}〕</span>
          <button type="button" :disabled="busy" @click="openSource(source.ref)">{{ handoverSourceTitle(source) }}</button>
        </li>
      </ul>
      <article v-if="sourcePreview">
        <h5>{{ handoverSourceTitle(sourcePreview) }} · {{ sourcePreview.type === 'TASK'
          ? `生成时任务版本 ${sourcePreview.version}` : sourceCaptions[sourcePreview.type] }}</h5>
        <pre>{{ handoverSourceBody(sourcePreview) }}</pre>
      </article>
    </details>
    <form @submit.prevent="save">
      <fieldset :disabled="!editable || busy">
        <legend>说明内容</legend>
        <label>说明标题 <input v-model="note.title" maxlength="200" required /></label>
        <fieldset v-for="section in note.sections" :key="section.type">
          <legend>{{ handoverSections[section.type] }}</legend>
          <p v-if="!section.points.length">暂无条目。</p>
          <fieldset v-for="(point, index) in section.points" :key="index">
            <legend>条目 {{ index + 1 }}</legend>
            <label>内容 <textarea v-model="point.text" maxlength="2000" rows="2" required></textarea></label>
            <label>证据类型
              <select v-model="point.basis">
                <option v-for="(label, key) in handoverBases" :key="key" :value="key">{{ label }}</option>
              </select>
            </label>
            <div v-for="source in draft.sources" :key="source.ref">
              <label><input v-model="point.sourceRefs" type="checkbox" :value="source.ref" />〔{{ source.ref }}〕 {{ handoverSourceTitle(source) }}</label>
            </div>
            <p v-if="point.basis === 'RECORD' && !validEvidence(point)">正式记录须引用任务、文档或任务活动。</p>
            <button v-if="editable" type="button" @click="section.points.splice(index, 1)">移除条目</button>
          </fieldset>
          <button v-if="editable && section.points.length < 20" type="button"
            @click="section.points.push({ text: '', basis: 'INFERENCE', sourceRefs: [] })">添加条目</button>
        </fieldset>
      </fieldset>
      <div v-if="editable" class="actions">
        <button :disabled="busy || !dirty || !valid">保存接手草案</button>
        <button type="button" :disabled="busy || dirty" @click="discard">放弃草案</button>
      </div>
    </form>
    <fieldset v-if="editable" :disabled="busy">
      <legend>发布目标</legend>
      <label><input v-model="destination" type="radio" value="new" />新建接手说明</label>
      <label><input v-model="destination" type="radio" value="existing" />向现有接手说明发布新版本</label>
      <template v-if="destination === 'existing'">
        <label>选择接手说明
          <select v-model="targetId">
            <option value="">请选择</option>
            <option v-for="item in handoverDocuments" :key="item.documentId" :value="item.documentId">{{ item.title }}</option>
          </select>
        </label>
        <p v-if="referencesLoading">正在读取接手说明…</p>
        <p v-else-if="referencesLoaded && !handoverDocuments.length">此任务暂无已发布的接手说明。</p>
        <p v-if="target">当前文档版本 {{ target.version }} · 正文 v{{ target.currentRevision.revisionNo }}</p>
        <details v-if="target">
          <summary>查看目标当前正文</summary>
          <h5>{{ target.currentRevision.title }} · v{{ target.currentRevision.revisionNo }}</h5>
          <pre>{{ target.currentRevision.contentMarkdown }}</pre>
        </details>
        <p v-if="targetConflict" role="alert">版本发生冲突，请刷新目标版本后核对再发布；本地编辑已保留。</p>
        <button type="button" :disabled="!targetId || targetLoading" @click="loadTarget">刷新目标版本</button>
        <button type="button" :disabled="referencesLoading" @click="loadReferences">刷新接手说明列表</button>
      </template>
      <p v-if="targetError" role="alert" class="error">{{ targetError }}</p>
      <button type="button" :disabled="busy || dirty || !destination || (destination === 'existing' && (!target || targetLoading || targetConflict))" @click="publish">发布接手说明</button>
    </fieldset>
    <button v-if="draft.publishedNote" type="button" :disabled="busy" @click="openPublished">查看发布版本</button>
    <article v-if="publishedPreview">
      <h5>{{ publishedPreview.title }} · v{{ publishedPreview.revisionNo }}</h5>
      <pre>{{ publishedPreview.contentMarkdown }}</pre>
    </article>
  </section>
</template>

<style scoped>
.handover-note { margin-block: 1rem; }
.actions { display: flex; align-items: center; flex-wrap: wrap; gap: .6rem; margin-block: .6rem; }
form, fieldset { display: grid; gap: .55rem; max-width: 42rem; }
fieldset { border: 1px solid #dce3ec; min-width: 0; }
label { display: block; }
button, input, select, textarea { font: inherit; }
textarea { display: block; width: 100%; box-sizing: border-box; }
button { justify-self: start; }
pre { white-space: pre-wrap; overflow-wrap: anywhere; }
.error { color: #a52832; }
</style>
