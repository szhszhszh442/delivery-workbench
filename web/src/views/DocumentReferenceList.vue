<script setup lang="ts">
import { ref } from 'vue'
import { ApiError, describeApiError, request } from '@/shared/api/http'
import { documentReferencePurposes, documentsPath, type DocumentReference, type Revision } from '../api/documents'
import HandoverEvidence from './HandoverEvidence.vue'

const props = defineProps<{
  projectId: string
  references: DocumentReference[]
  canRemove?: boolean
  disabled?: boolean
}>()
const emit = defineEmits<{ remove: [id: string]; sessionExpired: []; checkAccess: [] }>()
const preview = ref<{ refId: string; revision: Revision }>()
const loading = ref(false)
const error = ref('')

async function openReference(reference: DocumentReference) {
  if (loading.value) return
  error.value = ''
  if (preview.value?.refId === reference.id) {
    preview.value = undefined
    return
  }
  loading.value = true
  try {
    const path = documentsPath(props.projectId)
    const revision = await request<Revision>(`${path}/${reference.documentId}/revisions/${reference.documentRevisionId}`)
    preview.value = { refId: reference.id, revision }
  } catch (failure) {
    if (failure instanceof ApiError && failure.status === 401) emit('sessionExpired')
    else {
      error.value = describeApiError(failure, '无法读取该文档版本，请重试')
      if (failure instanceof ApiError && [403, 404].includes(failure.status)) emit('checkAccess')
    }
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <p v-if="error" role="alert" class="error">{{ error }}</p>
  <ul class="references">
    <li v-for="reference in references" :key="reference.id">
      <div class="actions">
        <span>{{ documentReferencePurposes[reference.purpose] }}</span>
        <button type="button" :disabled="loading" :aria-expanded="preview?.refId === reference.id"
          @click="openReference(reference)">{{ reference.title }} · v{{ reference.revisionNo }}</button>
        <button v-if="canRemove" type="button" :disabled="disabled" @click="emit('remove', reference.id)">移除</button>
      </div>
      <p class="reason">{{ reference.reason }}</p>
      <pre v-if="preview && preview.refId === reference.id">{{ preview.revision.contentMarkdown }}</pre>
      <HandoverEvidence v-if="preview?.refId === reference.id && reference.purpose === 'HANDOVER'"
        :path="`${documentsPath(projectId)}/${reference.documentId}/revisions/${reference.documentRevisionId}/handover-sources`"
        @check-access="emit('checkAccess')" @session-expired="emit('sessionExpired')" />
    </li>
  </ul>
</template>

<style scoped>
.references { display: grid; gap: 0.6rem; padding-left: 1.25rem; }
.actions { display: flex; align-items: center; flex-wrap: wrap; gap: 0.55rem; }
button { font: inherit; padding: 0.45rem 0.65rem; }
.reason { white-space: pre-wrap; overflow-wrap: anywhere; margin: 0.4rem 0; }
pre { white-space: pre-wrap; overflow-wrap: anywhere; padding: 0.75rem; background: #f2f5f9; }
.error { color: #a02020; }
</style>
