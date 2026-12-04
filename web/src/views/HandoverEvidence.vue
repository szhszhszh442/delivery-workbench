<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { handoverSourceBody, handoverSourceTitle, type CapturedSource, type PublishedHandoverSource } from '../api/ai'
import { ApiError, describeApiError, request } from '@/shared/api/http'

const props = defineProps<{ path: string }>()
const emit = defineEmits<{ sessionExpired: []; checkAccess: [] }>()
const sources = ref<PublishedHandoverSource[]>()
const preview = ref<CapturedSource>()
const loading = ref(false)
const error = ref('')
const labels = { TASK: '任务版本', DOCUMENT: '固定文档修订 ID', COMMENT: '固定评论修订 ID', ACTIVITY: '任务活动 ID' }

async function read(source?: PublishedHandoverSource) {
  if (loading.value) return
  error.value = ''
  const closing = source && preview.value?.ref === source.ref
  if (closing) {
    preview.value = undefined
    return
  }

  loading.value = true
  try {
    if (source) {
      preview.value = await request<CapturedSource>(`${props.path}/${encodeURIComponent(source.ref)}`)
    } else {
      sources.value = await request<PublishedHandoverSource[]>(props.path)
    }
  } catch (failure) {
    if (failure instanceof ApiError && failure.status === 401) emit('sessionExpired')
    else {
      error.value = describeApiError(failure, '无法读取引用证据，请重试')
      if (failure instanceof ApiError && [403, 404].includes(failure.status)) emit('checkAccess')
    }
  } finally {
    loading.value = false
  }
}

onMounted(() => { void read() })
</script>

<template>
  <section aria-label="引用证据" :aria-busy="loading">
    <h5>引用证据</h5>
    <p v-if="error" role="alert" class="error">
      {{ error }}
      <button v-if="!sources" type="button" @click="read()">重试读取</button>
    </p>
    <p v-else-if="!sources && loading" role="status">正在读取引用证据</p>
    <p v-else-if="sources && !sources.length">此版本未引用证据。</p>
    <ul v-if="sources?.length">
      <li v-for="source in sources" :key="source.ref">
        <button type="button" :disabled="loading" :aria-expanded="preview?.ref === source.ref" @click="read(source)">
          〔{{ source.ref }}〕 {{ handoverSourceTitle(source) }} · {{ labels[source.type] }} {{ source.version }}
        </button>
        <pre v-if="preview?.ref === source.ref">{{ handoverSourceBody(preview) }}</pre>
      </li>
    </ul>
  </section>
</template>

<style scoped>
h5 { margin: 0.75rem 0 0.4rem; }
ul { display: grid; gap: 0.4rem; padding-left: 1.25rem; }
button { font: inherit; padding: 0.45rem 0.65rem; text-align: left; }
pre { white-space: pre-wrap; overflow-wrap: anywhere; padding: 0.75rem; background: #f2f5f9; }
.error { color: #a02020; }
</style>
