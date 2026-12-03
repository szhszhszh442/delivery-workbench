<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { ApiError, describeApiError, request } from '@/shared/api/http'
import { createCommandSender } from '@/shared/api/commands'
import { list, type Page, type Project, type ProjectMember } from '../api/directory'
import DocumentTaskReferences from './DocumentTaskReferences.vue'
import {
  documentKinds, documentsPath, type DocumentKind, type DocumentSummary, type ProjectDocument,
  type Revision, type RevisionSummary,
} from '../api/documents'

const props = defineProps<{ project: Project; members: ProjectMember[] }>()
const emit = defineEmits<{ sessionExpired: []; checkAccess: []; openTask: [id: string]; draftChange: [dirty: boolean] }>()
const path = documentsPath(props.project.id)
const command = createCommandSender()
const directory = ref<Page<DocumentSummary>>()
const directoryRegion = ref<HTMLElement>()
const requestedPage = ref(1)
const directoryLoading = ref(false)
const directoryError = ref('')
const searchTitle = ref('')
const searchKind = ref<DocumentKind | ''>('')
const filters = ref({ title: '', kind: '' as DocumentKind | '' })
const revisions = ref<RevisionSummary[]>([])
const historyError = ref('')
const historyLoading = ref(false)
const historyRegion = ref<HTMLElement>()
const current = ref<ProjectDocument>()
const preview = ref<Revision>()
const previewTitle = ref<HTMLElement>()
const draft = ref<{ base?: ProjectDocument; kind: DocumentKind; title: string; contentMarkdown: string; changeNote: string }>()
const newest = ref<ProjectDocument>()
const draftDirty = computed(() => {
  if (!draft.value) return false
  const { base, kind, title, contentMarkdown, changeNote } = draft.value
  if (changeNote.trim()) return true
  if (!base) return Boolean(title.trim() || contentMarkdown.trim() || kind !== 'GENERAL')
  return title.trim() !== base.title || contentMarkdown !== base.currentRevision.contentMarkdown
})
const busy = ref(false)
const error = ref('')
const conflict = ref(false)
const canEdit = computed(() => props.project.status === 'ACTIVE' && props.project.currentRole !== 'OBSERVER')
const filtering = computed(() => Boolean(filters.value.title || filters.value.kind))
const pageCount = computed(() => directory.value ? Math.max(1, Math.ceil(directory.value.total / directory.value.pageSize)) : 1)

function handle(failure: unknown, feedback = error) {
  if (failure instanceof ApiError && failure.status === 401) {
    emit('sessionExpired')
  } else {
    feedback.value = describeApiError(failure, '连接中断，请重试')
    if (failure instanceof ApiError && (failure.status === 403 || failure.status === 404)) emit('checkAccess')
  }
}

async function run(action: () => Promise<void>, clearError = true) {
  if (busy.value) return
  busy.value = true
  if (clearError) error.value = ''
  try {
    await action()
  } catch (failure) {
    handle(failure)
  } finally {
    busy.value = false
  }
}

async function loadDirectory(page = requestedPage.value) {
  const query = new URLSearchParams()
  if (filters.value.title) query.set('q', filters.value.title)
  if (filters.value.kind) query.set('kind', filters.value.kind)
  async function read(target: number) {
    requestedPage.value = target
    query.set('page', String(target))
    return request<Page<DocumentSummary>>(`${path}?${query}`)
  }
  directoryLoading.value = true
  try {
    const result = await read(page)
    const last = Math.max(1, Math.ceil(result.total / result.pageSize))
    directory.value = result.page > last ? await read(last) : result
    directoryError.value = ''
  } catch (failure) {
    if (failure instanceof ApiError && [401, 403, 404].includes(failure.status)) directory.value = undefined
    handle(failure, directoryError)
  } finally {
    directoryLoading.value = false
  }
}

function applyDocument(document: ProjectDocument) {
  if (current.value?.id !== document.id) {
    revisions.value = []
    historyError.value = ''
  }
  current.value = document
  const revision = document.currentRevision
  preview.value = revision
  if (!revisions.value.some((item) => item.id === revision.id)) {
    revisions.value = [revision, ...revisions.value]
  }
}

async function loadHistory(id: string) {
  historyLoading.value = true
  try {
    revisions.value = await list<RevisionSummary>(`${path}/${id}/revisions`)
    historyError.value = ''
  } catch (failure) {
    if (failure instanceof ApiError && [401, 403, 404].includes(failure.status)) revisions.value = []
    handle(failure, historyError)
  } finally {
    historyLoading.value = false
  }
}

async function loadDocument(id: string) {
  applyDocument(await request<ProjectDocument>(`${path}/${id}`))
  await loadHistory(id)
}

async function retryHistory(event: MouseEvent) {
  const id = current.value?.id
  if (!id) return
  const hadFocus = document.activeElement === event.currentTarget
  await run(() => loadHistory(id), false)
  await nextTick()
  if (hadFocus && document.activeElement === document.body) historyRegion.value?.focus()
}

async function refresh() {
  const id = current.value?.id
  await loadDirectory()
  if (id) await loadDocument(id)
}

function searchDocuments(title: string, kind: DocumentKind | '') {
  return run(async () => {
    searchTitle.value = title.trim()
    searchKind.value = kind
    if (searchTitle.value !== filters.value.title || kind !== filters.value.kind) {
      directory.value = undefined
      directoryError.value = ''
    }
    filters.value = { title: searchTitle.value, kind }
    await loadDirectory(1)
  }, false)
}

async function openDirectoryPage(page: number, event: MouseEvent) {
  const hadFocus = document.activeElement === event.currentTarget
  await run(() => loadDirectory(page), false)
  await nextTick()
  if (hadFocus && document.activeElement === document.body) directoryRegion.value?.focus()
}

function start(base?: ProjectDocument) {
  error.value = ''
  draft.value = {
    base, kind: base?.kind ?? 'GENERAL', title: base?.title ?? '',
    contentMarkdown: base?.currentRevision.contentMarkdown ?? '', changeNote: '',
  }
}

function cancel() {
  draft.value = undefined
  conflict.value = false
  newest.value = undefined
  error.value = ''
}

function save() {
  const value = draft.value
  if (!value || conflict.value || !canEdit.value) return
  return run(async () => {
    const { base, kind, title, contentMarkdown, changeNote } = value
    const content = { title, contentMarkdown, changeNote }
    let result: ProjectDocument
    try {
      result = base
        ? await command<ProjectDocument>(`${path}/${base.id}/revisions`, {
          ...content, expectedVersion: base.version, baseRevisionId: base.currentRevision.id,
        })
        : await command<ProjectDocument>(path, { ...content, kind })
    } catch (failure) {
      if (failure instanceof ApiError && failure.code === 'VERSION_CONFLICT') {
        conflict.value = true
      }
      throw failure
    }
    cancel()
    applyDocument(result)
    await loadDirectory()
    await loadHistory(result.id)
  })
}

function compare() {
  const id = draft.value?.base?.id
  if (id) return run(async () => { newest.value = await request<ProjectDocument>(`${path}/${id}`) })
}

function useLatestBase() {
  if (!draft.value || !newest.value) return
  draft.value.base = newest.value
  newest.value = undefined
  conflict.value = false
  error.value = ''
}

function viewRevision(revisionId: string, jump = false) {
  const documentId = current.value?.id
  if (!documentId) return
  return run(async () => {
    preview.value = await request<Revision>(`${path}/${documentId}/revisions/${revisionId}`)
    if (jump) {
      await nextTick()
      previewTitle.value?.focus({ preventScroll: true })
      previewTitle.value?.scrollIntoView({ block: 'start' })
    }
  })
}

function editorName(id: string) {
  return props.members.find((member) => member.id === id)?.user.displayName ?? id
}

onMounted(() => run(loadDirectory))
watch(draftDirty, (dirty) => emit('draftChange', dirty), { immediate: true })
onUnmounted(() => emit('draftChange', false))
</script>

<template>
  <section class="documents" aria-labelledby="project-documents-title">
    <header>
      <h3 id="project-documents-title" class="visually-hidden">项目文档</h3>
      <button type="button" :disabled="busy || !!draft" @click="run(() => refresh())">刷新文档</button>
      <button v-if="canEdit" type="button" :disabled="busy || !!draft" @click="start()">新建文档</button>
    </header>
    <form class="choices filters" role="search" aria-label="搜索项目文档" @submit.prevent="searchDocuments(searchTitle, searchKind)">
      <label for="document-title-search">文档标题</label>
      <input id="document-title-search" v-model="searchTitle" type="search" maxlength="200" :disabled="busy || !!draft">
      <label for="document-kind-search">文档类型</label>
      <select id="document-kind-search" v-model="searchKind" :disabled="busy || !!draft">
        <option value="">全部类型</option>
        <option v-for="(label, kind) in documentKinds" :key="kind" :value="kind">{{ label }}</option>
      </select>
      <button :disabled="busy || !!draft">搜索文档</button>
      <button v-if="filtering" type="button" :disabled="busy || !!draft" @click="searchDocuments('', '')">清除搜索</button>
    </form>
    <p v-if="error" role="alert" class="error">{{ error }}</p>
    <section ref="directoryRegion" aria-label="文档目录" tabindex="-1">
      <div v-if="directoryError">
        <p role="alert" class="error">{{ directoryError }}</p>
        <button type="button" :disabled="busy || !!draft" @click="openDirectoryPage(requestedPage, $event)">重试读取文档目录</button>
      </div>
      <p v-if="directoryLoading" role="status">正在读取文档目录…</p>
      <p v-else-if="directory && !directory.items.length && !directoryError && !draft">{{ filtering ? '没有符合筛选的文档。' : '暂无文档。' }}</p>
      <ul v-if="directory?.items.length" class="choices" role="list">
        <li v-for="entry in directory.items" :key="entry.id">
          <button type="button" :disabled="busy || !!draft" :aria-pressed="current?.id === entry.id"
            @click="run(() => loadDocument(entry.id))">{{ entry.title }} · {{ documentKinds[entry.kind] }} · v{{ entry.revisionNo }}</button>
        </li>
      </ul>
      <div v-if="directory && pageCount > 1" class="choices" role="group" aria-label="文档目录分页">
        <button type="button" aria-label="上一页文档" :disabled="busy || !!draft || directory.page <= 1"
          @click="openDirectoryPage(directory.page - 1, $event)">上一页</button>
        <span role="status">第 {{ directory.page }} / {{ pageCount }} 页</span>
        <button type="button" aria-label="下一页文档" :disabled="busy || !!draft || directory.page >= pageCount"
          @click="openDirectoryPage(directory.page + 1, $event)">下一页</button>
      </div>
    </section>

    <form v-if="draft" @submit.prevent="save">
      <fieldset :disabled="busy || !canEdit">
        <legend>{{ draft.base ? '保存新版本' : '新建文档' }}</legend>
        <label v-if="!draft.base">类型
          <select v-model="draft.kind">
            <option v-for="(name, kind) in documentKinds" :key="kind" :value="kind">{{ name }}</option>
          </select>
        </label>
        <label>标题 <input v-model="draft.title" required maxlength="200"></label>
        <label>正文（Markdown）<textarea v-model="draft.contentMarkdown" rows="8" required maxlength="60000"></textarea></label>
        <label>变更说明 <input v-model="draft.changeNote" maxlength="500"></label>
      </fieldset>
      <div v-if="conflict">
        <p>已保留你的稿件。请对照最新正文，合并需要保留的内容，再确认采用新的保存基准。</p>
        <button type="button" :disabled="busy" @click="compare">查看最新版本</button>
        <div v-if="newest">
          <h4>v{{ newest.currentRevision.revisionNo }} · {{ newest.title }}</h4>
          <pre>{{ newest.currentRevision.contentMarkdown }}</pre>
          <button type="button" :disabled="busy || !canEdit" @click="useLatestBase">保留我的稿件，采用此保存基准</button>
        </div>
      </div>
      <div class="choices">
        <button :disabled="busy || conflict || !canEdit || !draft.title.trim() || !draft.contentMarkdown.trim()">保存</button>
        <button type="button" :disabled="busy" @click="cancel">取消编辑</button>
      </div>
    </form>

    <article v-else-if="current && preview">
      <header>
        <h4 ref="previewTitle" tabindex="-1">{{ preview.title }} · v{{ preview.revisionNo }}</h4>
        <button v-if="canEdit" type="button" :disabled="busy" @click="start(current)">编辑当前版本</button>
      </header>
      <p>{{ editorName(preview.editorMemberId) }} · {{ new Date(preview.createdAt).toLocaleString() }}</p>
      <p v-if="preview.changeNote">{{ preview.changeNote }}</p>
      <pre>{{ preview.contentMarkdown }}</pre>
      <section ref="historyRegion" tabindex="-1" aria-label="文档版本历史">
        <div v-if="historyError">
          <p role="alert" class="error">{{ historyError }}</p>
          <button type="button" :disabled="busy" @click="retryHistory">重试读取版本历史</button>
        </div>
        <p v-if="historyLoading" role="status">正在读取版本历史…</p>
        <details>
          <summary>版本历史</summary>
          <ul class="choices" role="list">
            <li v-for="item in revisions" :key="item.id">
              <button type="button" :disabled="busy" :aria-pressed="preview.id === item.id"
                @click="viewRevision(item.id)">v{{ item.revisionNo }} · {{ item.title }}</button>
            </li>
          </ul>
        </details>
      </section>
      <DocumentTaskReferences :key="current.id" :project-id="project.id" :document-id="current.id"
        :revisions="revisions" :disabled="busy" @open-task="emit('openTask', $event)"
        @open-revision="viewRevision($event, true)" @check-access="emit('checkAccess')"
        @session-expired="emit('sessionExpired')" />
    </article>
  </section>
</template>

<style scoped>
.documents { border-top: 1px solid #dce3ec; padding-top: 1rem; margin-block: 1.25rem; }
header, .choices { display: flex; gap: 0.55rem; align-items: center; flex-wrap: wrap; }
h3, h4 { margin: 0; }
ul.choices { padding-left: 0; list-style: none; }
.choices li { min-width: 0; max-width: 100%; }
.choices li button { max-width: 100%; overflow-wrap: anywhere; text-align: start; }
form, fieldset, label { display: grid; gap: 0.55rem; }
fieldset { border: 1px solid #dce3ec; min-width: 0; }
form { max-width: 42rem; }
.filters { margin-block: 0.65rem; }
.filters input { min-width: 0; max-width: 100%; box-sizing: border-box; }
button, input, select, textarea { font: inherit; padding: 0.45rem 0.65rem; }
pre { white-space: pre-wrap; overflow-wrap: anywhere; padding: 0.75rem; background: #f2f5f9; }
.error { color: #a02020; }
</style>
