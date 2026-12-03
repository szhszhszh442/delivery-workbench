<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ApiError, describeApiError } from '@/shared/api/http'
import type { Page } from '../api/directory'
import { documentReferencePurposes, getDocumentTasks, type DocumentTaskReference, type RevisionSummary } from '../api/documents'
import { taskStatusNames } from '../api/tasks'

const props = defineProps<{ projectId: string; documentId: string; revisions: RevisionSummary[]; disabled: boolean }>()
const emit = defineEmits<{ sessionExpired: []; checkAccess: []; openTask: [id: string]; openRevision: [id: string] }>()
const page = ref<Page<DocumentTaskReference>>()
const revisionId = ref('')
const requestedPage = ref(1)
const busy = ref(false)
const error = ref('')

async function load(next = 1) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  requestedPage.value = next
  try {
    const result = await getDocumentTasks(props.projectId, props.documentId, next, revisionId.value)
    const lastPage = Math.max(1, Math.ceil(result.total / result.pageSize))
    requestedPage.value = Math.min(next, lastPage)
    page.value = next > lastPage
      ? await getDocumentTasks(props.projectId, props.documentId, requestedPage.value, revisionId.value) : result
  } catch (failure) {
    if (failure instanceof ApiError && failure.status === 401) {
      page.value = undefined
      emit('sessionExpired')
    } else {
      error.value = describeApiError(failure, '暂时无法读取引用任务，请重试')
      if (failure instanceof ApiError && (failure.status === 403 || failure.status === 404)) {
        page.value = undefined
        emit('checkAccess')
      }
    }
  } finally {
    busy.value = false
  }
}

function changeRevision() {
  page.value = undefined
  return load()
}

onMounted(() => load())
</script>

<template>
  <section class="references" aria-labelledby="document-task-references-title" :aria-busy="busy">
    <h5 id="document-task-references-title">引用任务</h5>
    <div class="actions">
      <label>引用版本
        <select v-model="revisionId" :disabled="busy" @change="changeRevision">
          <option value="">全部版本</option>
          <option v-for="revision in revisions" :key="revision.id" :value="revision.id">
            v{{ revision.revisionNo }} · {{ revision.title }}
          </option>
        </select>
      </label>
      <button type="button" :disabled="busy" @click="load(requestedPage)">刷新引用任务</button>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="page && !page.items.length">所选范围暂无任务引用。</p>
    <ul v-else-if="page" class="tasks">
      <li v-for="reference in page.items" :key="reference.referenceId">
        <div class="actions">
          <button type="button" :disabled="busy || disabled" @click="emit('openTask', reference.taskId)">{{ reference.taskTitle }}</button>
          <span>{{ taskStatusNames[reference.taskStatus] }} · {{ documentReferencePurposes[reference.purpose] }}</span>
          <button type="button" :disabled="busy || disabled" @click="emit('openRevision', reference.documentRevisionId)">
            v{{ reference.revisionNo }} · {{ reference.revisionTitle }}
          </button>
        </div>
        <p>{{ reference.reason }}</p>
      </li>
    </ul>
    <div v-if="page && page.total > page.pageSize" class="actions">
      <button type="button" :disabled="busy || page.page === 1" @click="load(page.page - 1)">上一页</button>
      <span>第 {{ page.page }} 页</span>
      <button type="button" :disabled="busy || page.page * page.pageSize >= page.total"
        @click="load(page.page + 1)">下一页</button>
    </div>
  </section>
</template>

<style scoped>
.references { border-top: 1px solid #dce3ec; margin-top: 1rem; padding-top: .85rem; }
h5 { font-size: 1rem; margin: 0 0 .55rem; }
.actions { display: flex; align-items: center; flex-wrap: wrap; gap: .55rem; }
.tasks { list-style: none; padding: 0; display: grid; gap: .65rem; overflow-wrap: anywhere; }
.tasks p { margin: .25rem 0 0; }
button, select { font: inherit; padding: .45rem .65rem; }
.error { color: #a52832; }
</style>
