<script setup lang="ts">
import { computed, nextTick, onMounted, ref, useId } from 'vue'
import { Check, ChevronDown, ChevronLeft, ChevronRight, FileText, RefreshCw, Search } from 'lucide-vue-next'
import { PopoverContent, PopoverPortal, PopoverRoot, PopoverTrigger } from 'reka-ui'
import { ApiError, describeApiError } from '@/shared/api/http'
import { list, type Page } from '../api/directory'
import { documentKinds, documentsPath, getProjectDocuments, type DocumentSummary, type RevisionSummary } from '../api/documents'

const props = defineProps<{ projectId: string; disabled: boolean }>()
const emit = defineEmits<{ sessionExpired: []; checkAccess: []; documentSelected: [id: string] }>()
const model = defineModel<string>({ required: true })
const path = documentsPath(props.projectId)
const revisionFieldId = useId()
const searchInput = ref<HTMLInputElement>()
const optionList = ref<HTMLElement>()
const open = ref(false)
const documents = ref<Page<DocumentSummary>>()
const searchTitle = ref('')
const titleFilter = ref('')
const requestedPage = ref(1)
const selected = ref<DocumentSummary>()
const revisions = ref<RevisionSummary[]>([])
const documentId = ref('')
const loading = ref<'documents' | 'revisions'>()
const directoryError = ref('')
const revisionError = ref('')
const pageCount = computed(() => documents.value ? Math.max(1, Math.ceil(documents.value.total / documents.value.pageSize)) : 1)

function handle(failure: unknown, fallback: string, feedback: typeof directoryError) {
  if (failure instanceof ApiError && failure.status === 401) {
    emit('sessionExpired')
  } else {
    feedback.value = describeApiError(failure, fallback)
    if (failure instanceof ApiError && (failure.status === 403 || failure.status === 404)) emit('checkAccess')
  }
}

async function loadDocuments(page = requestedPage.value) {
  if (loading.value) return
  loading.value = 'documents'
  function read(target: number) {
    requestedPage.value = target
    return getProjectDocuments(props.projectId, target, titleFilter.value)
  }
  try {
    const result = await read(page)
    const last = Math.max(1, Math.ceil(result.total / result.pageSize))
    documents.value = result.page > last ? await read(last) : result
    if (selected.value) selected.value = documents.value.items.find((item) => item.id === documentId.value) ?? selected.value
    directoryError.value = ''
  } catch (failure) {
    if (failure instanceof ApiError && [401, 403, 404].includes(failure.status)) documents.value = undefined
    handle(failure, '无法读取候选文档，请重试', directoryError)
  } finally {
    loading.value = undefined
  }
}

function searchDocuments() {
  if (props.disabled || loading.value) return
  const title = searchTitle.value.trim()
  if (title !== titleFilter.value) {
    documents.value = undefined
    directoryError.value = ''
  }
  titleFilter.value = title
  return loadDocuments(1)
}

async function openPage(page: number, event: MouseEvent) {
  const hadFocus = document.activeElement === event.currentTarget
  await loadDocuments(page)
  await nextTick()
  if (hadFocus && document.activeElement === document.body) searchInput.value?.focus()
}

function focusSearch(event: Event) {
  event.preventDefault()
  void nextTick(() => searchInput.value?.focus())
}

function focusFirstOption() {
  optionList.value?.querySelector<HTMLButtonElement>('button:enabled')?.focus()
}

function moveOption(event: KeyboardEvent, direction: number) {
  const options = Array.from(optionList.value?.querySelectorAll<HTMLButtonElement>('button:not(:disabled)') ?? [])
  const index = options.indexOf(event.currentTarget as HTMLButtonElement)
  const next = index + direction
  if (next < 0) searchInput.value?.focus()
  else options[next]?.focus()
}

async function loadRevisions() {
  if (loading.value || !documentId.value) return
  loading.value = 'revisions'
  try {
    revisions.value = await list<RevisionSummary>(`${path}/${documentId.value}/revisions`)
    revisionError.value = ''
  } catch (failure) {
    handle(failure, '无法读取文档版本', revisionError)
  } finally {
    loading.value = undefined
  }
}

function chooseDocument(document: DocumentSummary) {
  open.value = false
  if (documentId.value === document.id) return
  selected.value = document
  documentId.value = document.id
  emit('documentSelected', document.id)
  model.value = ''
  revisions.value = []
  revisionError.value = ''
  void loadRevisions()
}

onMounted(loadDocuments)
</script>

<template>
  <section class="picker" aria-label="固定文档版本选择">
    <div class="field">
      <span class="field-label">文档</span>
      <PopoverRoot v-model:open="open">
        <PopoverTrigger as-child>
          <button type="button" class="document-trigger" :disabled="disabled || loading === 'revisions'"
            :aria-label="selected ? `文档，已选择 ${selected.title}` : '选择文档'">
            <FileText :size="17" aria-hidden="true" />
            <span :class="{ placeholder: !selected }">{{ selected?.title || '选择项目文档' }}</span>
            <ChevronDown :size="16" aria-hidden="true" />
          </button>
        </PopoverTrigger>
        <PopoverPortal>
          <PopoverContent as-child align="start" :side-offset="6" :collision-padding="12" @open-auto-focus="focusSearch">
            <div class="document-popover" aria-label="选择文档">
              <div class="search-row">
                <label class="search-field">
                  <span class="visually-hidden">查找文档标题</span>
                  <Search :size="16" aria-hidden="true" />
                  <input ref="searchInput" v-model="searchTitle" type="search" maxlength="200"
                    placeholder="搜索文档标题" :disabled="disabled" @keydown.enter.prevent="searchDocuments"
                    @keydown.down.prevent="focusFirstOption">
                </label>
                <button type="button" :disabled="disabled || !!loading" @click="searchDocuments">搜索</button>
              </div>
              <div v-if="directoryError" class="read-error">
                <p role="alert">{{ directoryError }}</p>
                <button type="button" :disabled="disabled || !!loading" @click="openPage(requestedPage, $event)">重试读取候选文档</button>
              </div>
              <p v-if="loading === 'documents'" class="message" role="status">正在读取候选文档…</p>
              <p v-else-if="documents && !documents.items.length && !directoryError" class="message">
                {{ titleFilter ? '没有符合标题的文档。' : '暂无项目文档。' }}
              </p>
              <ul v-if="documents?.items.length" ref="optionList" class="document-list" role="list">
                <li v-for="document in documents.items" :key="document.id">
                  <button type="button" class="document-option" :disabled="disabled || !!loading"
                    :aria-pressed="documentId === document.id" @click="chooseDocument(document)"
                    @keydown.down.prevent="moveOption($event, 1)" @keydown.up.prevent="moveOption($event, -1)">
                    <FileText :size="16" aria-hidden="true" />
                    <span class="document-copy">
                      <span class="document-title">{{ document.title }}</span>
                      <span class="document-meta">{{ documentKinds[document.kind] }} · 当前 v{{ document.revisionNo }}</span>
                    </span>
                    <Check v-if="documentId === document.id" :size="16" aria-hidden="true" />
                  </button>
                </li>
              </ul>
              <div v-if="documents && pageCount > 1" class="page-controls" role="group" aria-label="候选文档分页">
                <span role="status">第 {{ documents.page }} / {{ pageCount }} 页</span>
                <div>
                  <button type="button" aria-label="上一页文档" :disabled="disabled || !!loading || documents.page <= 1"
                    @click="openPage(documents.page - 1, $event)"><ChevronLeft :size="16" aria-hidden="true" /></button>
                  <button type="button" aria-label="下一页文档" :disabled="disabled || !!loading || documents.page >= pageCount"
                    @click="openPage(documents.page + 1, $event)"><ChevronRight :size="16" aria-hidden="true" /></button>
                </div>
              </div>
            </div>
          </PopoverContent>
        </PopoverPortal>
      </PopoverRoot>
    </div>
    <div v-if="documentId" class="field">
      <label :for="revisionFieldId" class="field-label">固定版本</label>
      <div class="revision-row">
        <select :id="revisionFieldId" v-model="model" :disabled="disabled || !!loading" required>
          <option value="">选择具体版本</option>
          <option v-for="revision in revisions" :key="revision.id" :value="revision.id">v{{ revision.revisionNo }} · {{ revision.title }}</option>
        </select>
        <button type="button" data-variant="quiet" class="refresh" aria-label="刷新版本" title="刷新版本"
          :disabled="disabled || !!loading" @click="loadRevisions"><RefreshCw :size="16" aria-hidden="true" /></button>
      </div>
      <p v-if="loading === 'revisions'" role="status">正在读取固定版本…</p>
      <p v-if="revisionError" class="error" role="alert">
        {{ revisionError }} <button type="button" :disabled="disabled || !!loading" @click="loadRevisions">重试</button>
      </p>
    </div>
  </section>
</template>

<style scoped>
.picker, .field { display: grid; gap: var(--space-2); min-width: 0; }
.picker { gap: var(--space-4); }
.field-label { font-weight: 600; }
.document-trigger { width: 100%; min-width: 0; justify-content: flex-start; text-align: left; }
.document-trigger span { flex: 1; min-width: 0; overflow-wrap: anywhere; }
.document-trigger svg, .document-option svg { flex: none; color: var(--color-text-muted); }
.placeholder, .document-meta, .page-controls { color: var(--color-text-muted); }
.revision-row { display: flex; align-items: center; gap: var(--space-1); min-width: 0; }
.revision-row select { flex: 1; width: 100%; min-width: 0; }
.refresh { flex: none; }
.document-popover {
  z-index: 10; width: min(26rem, calc(100vw - 1.5rem)); max-height: min(30rem, var(--reka-popover-content-available-height));
  display: flex; flex-direction: column; overflow: hidden; padding: var(--space-2);
  border: 1px solid var(--color-divider); border-radius: var(--radius-overlay);
  background: var(--color-surface); box-shadow: var(--shadow-overlay);
}
.search-row { display: flex; gap: var(--space-2); padding: var(--space-1); }
.search-field { display: flex; align-items: center; flex: 1; min-width: 0; padding-left: var(--space-2); border: 1px solid var(--color-control-border); border-radius: var(--radius-control); }
.search-field:focus-within { outline: 2px solid var(--color-focus); outline-offset: 2px; }
.search-field svg { flex: none; color: var(--color-text-muted); }
.search-field input { width: 100%; min-width: 0; border: 0; outline: 0; background: transparent; }
.document-list { min-height: 0; overflow-y: auto; margin: var(--space-2) 0 0; padding: 0; list-style: none; }
.document-option { width: 100%; align-items: flex-start; justify-content: flex-start; gap: var(--space-2); border: 0; padding: var(--space-2); text-align: left; }
.document-option > svg { margin-top: 0.2rem; }
.document-copy { display: grid; flex: 1; min-width: 0; gap: var(--space-1); }
.document-title { overflow-wrap: anywhere; font-weight: 600; }
.document-meta { font-size: 0.8rem; }
.page-controls { display: flex; align-items: center; justify-content: space-between; gap: var(--space-2); border-top: 1px solid var(--color-divider); padding: var(--space-2) var(--space-1) 0; }
.page-controls > div { display: flex; gap: var(--space-1); }
.page-controls button { min-width: 2.25rem; padding: var(--space-1); }
.message, .read-error { padding: var(--space-3) var(--space-2); }
.read-error { display: grid; gap: var(--space-2); }
.picker p, .document-popover p { margin: 0; }
.error { color: var(--color-error); }
</style>
