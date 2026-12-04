<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import { Plus } from 'lucide-vue-next'
import { ApiError, describeApiError, request } from '@/shared/api/http'
import { createCommandSender } from '@/shared/api/commands'
import { documentReferencePurposes, type DocumentReference, type DocumentReferencePurpose } from '../api/documents'
import type { Task } from '../api/tasks'
import DocumentReferenceList from './DocumentReferenceList.vue'
import DocumentRevisionPicker from './DocumentRevisionPicker.vue'

const props = defineProps<{ projectId: string; task: Task; taskPath: string; disabled: boolean }>()
const emit = defineEmits<{ updated: []; sessionExpired: []; checkAccess: []; draftChange: [dirty: boolean] }>()
const command = createCommandSender()
const path = `${props.taskPath}/document-references`
const references = ref<DocumentReference[]>()
const documentId = ref('')
const revisionId = ref('')
const purposes = ['BASIS', 'PLAN', 'DELIVERY'] as const satisfies readonly DocumentReferencePurpose[]
const purpose = ref<(typeof purposes)[number]>('BASIS')
const reason = ref('')
const pending = ref<{ kind: 'add' } | { kind: 'remove'; id: string }>()
const busy = ref(false)
const loading = ref(false)
const stale = ref(false)
const readError = ref('')
const writeError = ref('')
const canEdit = computed(() => props.task.allowedActions.includes('EDIT_DOCUMENT_REFERENCES'))
const dirty = computed(() => {
  if (!canEdit.value || !pending.value) return false
  return Boolean(reason.value.trim() || (pending.value.kind === 'add'
    && (documentId.value || revisionId.value || purpose.value !== 'BASIS')))
})
const disabled = computed(() => props.disabled || busy.value || loading.value || stale.value)
const scopeReferences = computed(() => references.value?.filter(reference => reference.purpose !== 'HANDOVER') ?? [])
const handovers = computed(() => references.value?.filter(reference => reference.purpose === 'HANDOVER') ?? [])
const removing = computed(() => {
  const operation = pending.value
  return operation?.kind === 'remove' ? scopeReferences.value.find((item) => item.id === operation.id) : undefined
})
let latestRead = 0

async function load() {
  const read = ++latestRead
  loading.value = true
  readError.value = ''
  try {
    const entries = await request<DocumentReference[]>(path)
    if (read === latestRead) references.value = entries
  } catch (failure) {
    if (read !== latestRead) return
    if (failure instanceof ApiError && failure.status === 401) emit('sessionExpired')
    else {
      readError.value = describeApiError(failure, '无法读取任务依据，请重试')
      if (failure instanceof ApiError && [403, 404].includes(failure.status)) emit('checkAccess')
    }
  } finally {
    if (read === latestRead) loading.value = false
  }
}

function cancel() {
  pending.value = undefined
  reason.value = ''
  documentId.value = ''
  revisionId.value = ''
  purpose.value = 'BASIS'
  writeError.value = ''
}

function chooseRemove(id: string) {
  cancel()
  pending.value = { kind: 'remove', id }
}

async function save() {
  const operation = pending.value
  if (!operation || disabled.value || !canEdit.value || !reason.value.trim()) return
  if (operation.kind === 'add' && !revisionId.value) return
  if (operation.kind === 'remove' && !removing.value) return
  busy.value = true
  writeError.value = ''
  try {
    const body = { expectedVersion: props.task.version, reason: reason.value.trim() }
    if (operation.kind === 'add') {
      await command(path, { ...body, documentRevisionId: revisionId.value, purpose: purpose.value })
    } else {
      await command(`${path}/${operation.id}`, body, 'DELETE')
    }
    cancel()
    emit('updated')
  } catch (failure) {
    if (failure instanceof ApiError && failure.status === 401) {
      emit('sessionExpired')
    } else {
      stale.value = failure instanceof ApiError && failure.code === 'VERSION_CONFLICT'
      writeError.value = describeApiError(failure, '操作结果尚未确认，可用同样的内容重试')
      if (failure instanceof ApiError && [403, 404].includes(failure.status)) emit('checkAccess')
    }
  } finally {
    busy.value = false
  }
}

watch(() => props.task, () => {
  if (stale.value) writeError.value = ''
  stale.value = false
  void load()
}, { immediate: true })
watch(dirty, (value) => emit('draftChange', value), { immediate: true })
onUnmounted(() => emit('draftChange', false))
</script>

<template>
  <section class="task-references">
    <div class="section-heading">
      <h4>文档依据</h4>
      <button v-if="canEdit && !pending" type="button" data-variant="quiet" :disabled="disabled" @click="pending = { kind: 'add' }">
        <Plus :size="16" aria-hidden="true" />添加引用
      </button>
    </div>
    <p v-if="readError" role="alert" class="error">
      {{ readError }} <button type="button" :disabled="loading" @click="load">重试读取</button>
    </p>
    <p v-else-if="references && !scopeReferences.length && !pending" class="empty">暂无文档依据。</p>
    <DocumentReferenceList v-if="scopeReferences.length" :references="scopeReferences" :project-id="projectId"
      :can-remove="canEdit && !pending" :disabled="disabled" @remove="chooseRemove"
      @check-access="emit('checkAccess')" @session-expired="emit('sessionExpired')" />
    <p v-if="writeError" class="error" role="alert">{{ writeError }}</p>
    <div v-if="stale">
      <p>已保留输入。载入最新任务后，请核对当前引用，再决定是否保存。</p>
      <button type="button" :disabled="props.disabled || busy" @click="emit('updated')">载入最新任务</button>
    </div>
    <form v-if="pending" @submit.prevent="save">
      <fieldset :disabled="disabled || !canEdit">
        <legend>{{ pending.kind === 'add' ? '添加固定版本' : '移除引用' }}</legend>
        <template v-if="pending.kind === 'add'">
          <label>用途
            <select v-model="purpose">
              <option v-for="key in purposes" :key="key" :value="key">{{ documentReferencePurposes[key] }}</option>
            </select>
          </label>
          <DocumentRevisionPicker v-model="revisionId" :project-id="projectId" :disabled="disabled || !canEdit"
            @document-selected="documentId = $event" @check-access="emit('checkAccess')" @session-expired="emit('sessionExpired')" />
        </template>
        <p v-else-if="removing">{{ removing.title }} · v{{ removing.revisionNo }}</p>
        <p v-else>该引用已移除。</p>
        <label>原因 <input v-model="reason" maxlength="500" required></label>
      </fieldset>
      <div class="form-actions">
        <button data-variant="primary" :disabled="disabled || !canEdit || !reason.trim() || (pending.kind === 'add' ? !revisionId : !removing)">
          {{ pending.kind === 'add' ? '保存引用' : '确认移除' }}
        </button>
        <button type="button" data-variant="quiet" :disabled="busy" @click="cancel">取消</button>
      </div>
    </form>
  </section>
  <section v-if="handovers.length" class="task-references" aria-label="已发布的接手说明">
    <h4>已发布的接手说明</h4>
    <DocumentReferenceList :references="handovers" :project-id="projectId"
      @check-access="emit('checkAccess')" @session-expired="emit('sessionExpired')" />
  </section>
</template>

<style scoped>
.task-references { border-top: 1px solid var(--color-divider); padding-top: var(--space-4); margin-block: var(--space-4); }
.section-heading, .form-actions { display: flex; align-items: center; flex-wrap: wrap; gap: var(--space-2); }
.section-heading { justify-content: space-between; max-width: 36rem; }
h4 { margin: 0; }
form, fieldset, label { display: grid; min-width: 0; }
form { max-width: 36rem; gap: var(--space-4); margin-top: var(--space-3); }
fieldset { gap: var(--space-4); margin: 0; padding: 0; border: 0; }
legend { padding: 0; margin-bottom: var(--space-3); font-weight: 600; }
label { gap: var(--space-2); font-weight: 600; }
label input, label select { width: 100%; min-width: 0; font-weight: 400; }
.empty { color: var(--color-text-muted); }
.error { color: var(--color-error); }
</style>
