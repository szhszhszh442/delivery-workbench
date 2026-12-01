<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { useQuery } from '@tanstack/vue-query'
import { createCommandSender } from '@/shared/api/commands'
import { ApiError, describeApiError, request, type WriteMethod } from '@/shared/api/http'
import type { taskKeys } from './queryKeys'

interface Item {
  id: string
  text: string
  checked: boolean
  version: number
}

type Editor = { kind: 'add' } | { kind: 'edit' | 'delete'; item: Item }

const props = defineProps<{
  queryKey: ReturnType<typeof taskKeys.checklist>
  path: string
  open: boolean
  canEdit: boolean
  disabled: boolean
}>()
const emit = defineEmits<{
  progress: [value: string | undefined]
  draftChange: [dirty: boolean]
  sessionExpired: []
  checkAccess: []
}>()

const query = useQuery({
  queryKey: props.queryKey,
  queryFn: ({ signal }) => request<{ items: Item[]; limit: number }>(props.path, { signal }),
  enabled: computed(() => props.open),
})
const command = createCommandSender()
const editor = ref<Editor>()
const draft = ref('')
const field = ref<HTMLInputElement>()
const confirmation = ref<HTMLButtonElement>()
const listHeading = ref<HTMLElement>()
const saving = ref(false)
const error = ref('')
const rowError = ref<string>()
const notice = ref('')
let returnFocus: HTMLElement | undefined

const accessLost = computed(() => query.error.value instanceof ApiError && [401, 403, 404].includes(query.error.value.status))
const list = computed(() => accessLost.value ? undefined : query.data.value)
const atLimit = computed(() => !!list.value && list.value.items.length >= list.value.limit)
const blocked = computed(() => props.disabled || saving.value || !!query.error.value)
const baseline = computed(() => editor.value?.kind !== 'add' ? editor.value?.item : undefined)
const current = computed(() => list.value?.items.find((item) => item.id === baseline.value?.id))
const stale = computed(() => !!baseline.value && current.value?.version !== baseline.value.version)
const dirty = computed(() => editor.value?.kind === 'add' ? !!draft.value
  : editor.value?.kind === 'edit' && draft.value !== editor.value.item.text)
const progress = computed(() => {
  const items = list.value?.items
  return items?.length ? `${items.filter((item) => item.checked).length}/${items.length} 项已勾选` : undefined
})

watch(dirty, (value) => emit('draftChange', value), { immediate: true })
watch(progress, (value) => emit('progress', value), { immediate: true })
watch(() => query.error.value, (failure) => {
  if (failure instanceof ApiError && failure.status === 401) emit('sessionExpired')
  else if (accessLost.value) emit('checkAccess')
})

async function begin(action: Editor, event: MouseEvent) {
  returnFocus = event.currentTarget as HTMLElement
  editor.value = action
  draft.value = action.kind === 'add' ? '' : action.item.text
  error.value = ''
  rowError.value = undefined
  notice.value = ''
  await nextTick()
  if (action.kind === 'delete') confirmation.value?.focus()
  else field.value?.focus()
}

async function closeEditor() {
  editor.value = undefined
  error.value = ''
  await nextTick()
  if (returnFocus?.isConnected && !returnFocus.matches(':disabled')) returnFocus.focus()
  else listHeading.value?.focus()
  returnFocus = undefined
}

function adoptVersion() {
  if (!editor.value || editor.value.kind === 'add' || !current.value) return
  editor.value = { kind: editor.value.kind, item: current.value }
  error.value = ''
}

async function write(path: string, body: object, method: WriteMethod, row?: string) {
  saving.value = true
  error.value = ''
  rowError.value = row
  notice.value = ''
  try {
    await command(path, body, method)
    const refreshed = await query.refetch()
    notice.value = refreshed.isError ? '修改已保存，清单刷新失败。' : '清单已更新。'
    return true
  } catch (failure) {
    if (failure instanceof ApiError) {
      if (failure.status === 401) emit('sessionExpired')
      if (failure.status === 403 || failure.code === 'STATE_CONFLICT') emit('checkAccess')
      if (failure.code === 'VERSION_CONFLICT' || failure.status === 404 || failure.status === 403) {
        await query.refetch()
      }
    }
    error.value = describeApiError(failure, '暂时无法更新清单，请重试。')
    return false
  } finally {
    saving.value = false
  }
}

async function save() {
  const action = editor.value
  if (!action || !props.canEdit || blocked.value || stale.value) return
  const text = draft.value.trim()
  if (action.kind !== 'delete' && !text) return
  const result = action.kind === 'add'
    ? await write(props.path, { text }, 'POST')
    : await write(`${props.path}/${action.item.id}`, action.kind === 'edit'
      ? { expectedVersion: action.item.version, text } : { expectedVersion: action.item.version },
    action.kind === 'edit' ? 'PATCH' : 'DELETE')
  if (result) await closeEditor()
}

async function toggle(item: Item, event: MouseEvent) {
  if (!props.canEdit || blocked.value || editor.value) return
  const control = event.currentTarget as HTMLInputElement
  await write(`${props.path}/${item.id}`, { expectedVersion: item.version, checked: !item.checked }, 'PATCH', item.id)
  await nextTick()
  if (control.isConnected && document.activeElement === document.body) control.focus()
}
</script>

<template>
  <div class="checklist">
    <div class="toolbar">
      <span ref="listHeading" tabindex="-1" class="visually-hidden">清单项目</span>
      <button v-if="list && canEdit" type="button" :disabled="blocked || !!editor || atLimit"
        @click="begin({ kind: 'add' }, $event)">添加清单项</button>
      <button v-if="list || query.isError.value" type="button" data-variant="quiet" :disabled="saving || query.isFetching.value"
        @click="query.refetch()">{{ query.isError.value ? '重试读取清单' : '刷新清单' }}</button>
    </div>

    <p v-if="query.isError.value" role="alert">{{ describeApiError(query.error.value, '暂时无法读取执行清单。') }}</p>
    <p v-else-if="query.isPending.value" role="status" class="skeleton"><span class="visually-hidden">正在读取执行清单</span></p>
    <p class="visually-hidden" role="status">{{ notice }}</p>
    <p v-if="notice && query.isError.value" aria-hidden="true">{{ notice }}</p>

    <template v-if="list">
      <p v-if="atLimit && canEdit" class="muted">此任务的清单已达到 {{ list.limit }} 项。</p>
      <p v-if="error && !editor && !list.items.some((item) => item.id === rowError)" role="alert">{{ error }}</p>
      <form v-if="editor" class="editor" @submit.prevent="save">
        <div v-if="editor.kind === 'delete'">
          <p>删除这项清单？</p>
          <p class="item-text">{{ editor.item.text }}</p>
        </div>
        <label v-else>
          <span>{{ editor.kind === 'edit' ? '编辑清单项' : '新的清单项' }}</span>
          <input ref="field" v-model="draft" required maxlength="500" :readonly="saving" />
        </label>
        <p v-if="error" role="alert">{{ error }}</p>
        <template v-if="stale">
          <p v-if="!current" role="status">这项清单已被删除。</p>
          <template v-else>
            <p role="status" class="item-text">最新内容：{{ current.text }}（{{ current.checked ? '已勾选' : '未勾选' }}）</p>
            <button type="button" :disabled="blocked || !canEdit" @click="adoptVersion">采用最新版本</button>
          </template>
        </template>
        <p v-if="!canEdit" role="status">当前只能查看清单。你仍可复制草稿。</p>
        <div class="toolbar">
          <button ref="confirmation" :data-variant="editor.kind === 'delete' ? undefined : 'primary'"
            :disabled="blocked || stale || !canEdit || (editor.kind !== 'delete' && !draft.trim())">
            {{ saving ? '正在保存' : editor.kind === 'delete' ? '确认删除' : '保存清单项' }}
          </button>
          <button type="button" data-variant="quiet" :disabled="saving" @click="closeEditor">取消</button>
        </div>
      </form>
      <p v-if="list.items.length === 0 && !editor" class="muted">还没有清单项。</p>
      <ul v-if="list.items.length">
        <li v-for="item in list.items" :key="item.id">
          <div class="item">
            <label v-if="canEdit" class="item-label">
              <input type="checkbox" :checked="item.checked" :disabled="blocked || !!editor"
                @click.prevent="toggle(item, $event)" />
              <span class="item-text">{{ item.text }}</span>
            </label>
            <div v-else class="read-only">
              <span class="item-text">{{ item.text }}</span>
              <span class="muted">{{ item.checked ? '已勾选' : '未勾选' }}</span>
            </div>
            <div v-if="canEdit" class="toolbar item-actions">
              <button type="button" data-variant="quiet" :aria-label="`编辑 ${item.text}`" :disabled="blocked || !!editor"
                @click="begin({ kind: 'edit', item }, $event)">编辑</button>
              <button type="button" data-variant="quiet" :aria-label="`删除 ${item.text}`" :disabled="blocked || !!editor"
                @click="begin({ kind: 'delete', item }, $event)">删除</button>
            </div>
          </div>
          <p v-if="error && rowError === item.id" role="alert">{{ error }}</p>
        </li>
      </ul>
    </template>
  </div>
</template>

<style scoped>
.checklist, .editor { display: grid; gap: var(--space-2); }
.checklist p, ul { margin: 0; }
.toolbar { display: flex; align-items: center; flex-wrap: wrap; gap: var(--space-1); }
.muted { color: var(--color-text-muted); }
.editor { justify-items: start; max-width: 42rem; padding-block: var(--space-2); }
.editor label { display: grid; gap: var(--space-1); width: 100%; }
ul { padding: 0; list-style: none; }
li { border-top: 1px solid var(--color-divider); }
.item { display: flex; align-items: center; justify-content: space-between; column-gap: var(--space-3); }
.item-label { display: flex; align-items: center; gap: var(--space-2); flex: 1; min-height: 2.75rem; min-width: 0; padding-block: var(--space-1); }
.item-label:has(input:enabled) { cursor: pointer; }
input[type="checkbox"] { flex: none; margin: 0; width: 1.125rem; height: 1.125rem; accent-color: var(--color-accent); }
.item-text { overflow-wrap: anywhere; white-space: pre-wrap; }
.item-actions { flex: none; }
.read-only { display: flex; align-items: baseline; justify-content: space-between; gap: var(--space-3); width: 100%; padding-block: var(--space-2); }
.read-only .muted { flex: none; }
@media (max-width: 479px) {
  .item { flex-direction: column; align-items: stretch; }
  .item-actions { align-self: end; }
}
</style>
