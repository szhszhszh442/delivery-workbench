<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { handoverActivityNames, type HandoverActivity } from '../api/ai'
import { ApiError, describeApiError, request } from '@/shared/api/http'
import type { CommentPage, CommentRevisionSummary, TaskComment } from '../api/comments'

const props = defineProps<{ projectId: string; taskId: string; type: 'COMMENT' | 'ACTIVITY'; objectId: string; version: string }>()
const emit = defineEmits<{ selected: [selection: { objectId: string; version: string }]; sessionExpired: []; checkAccess: [] }>()
const commentsPath = `/projects/${props.projectId}/comments`
const activitiesPath = `/projects/${props.projectId}/tasks/${props.taskId}/handover-activities`
const comments = ref<CommentPage<TaskComment>>()
const activities = ref<CommentPage<HandoverActivity>>()
const revisions = ref<CommentPage<CommentRevisionSummary>>()
const comment = ref<TaskComment>()
const busy = ref(false)
const error = ref('')
const page = computed(() => props.type === 'COMMENT' ? comments.value : activities.value)

async function run(operation: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    await operation()
  } catch (failure) {
    if (failure instanceof ApiError && failure.status === 401) emit('sessionExpired')
    else {
      error.value = describeApiError(failure, '无法读取来源，请重试')
      if (failure instanceof ApiError && (failure.status === 403 || failure.status === 404)) emit('checkAccess')
    }
  } finally {
    busy.value = false
  }
}

function loadPage(number = 1) {
  return run(async () => {
    if (props.type === 'COMMENT') {
      comments.value = await request<CommentPage<TaskComment>>(`${commentsPath}?taskId=${props.taskId}&page=${number}`)
    } else {
      activities.value = await request<CommentPage<HandoverActivity>>(`${activitiesPath}?page=${number}`)
    }
  })
}

function loadRevisions(number = 1) {
  const id = comment.value?.id
  if (id) return run(async () => {
    revisions.value = await request<CommentPage<CommentRevisionSummary>>(`${commentsPath}/${id}/revisions?page=${number}`)
  })
}

function chooseComment(event: Event) {
  const id = (event.target as HTMLSelectElement).value
  comment.value = comments.value?.items.find(item => item.id === id)
  revisions.value = undefined
  emit('selected', { objectId: id, version: '' })
  void loadRevisions()
}

function chooseRevision(event: Event) {
  emit('selected', { objectId: props.objectId, version: (event.target as HTMLSelectElement).value })
}

function chooseActivity(event: Event) {
  const id = (event.target as HTMLSelectElement).value
  emit('selected', { objectId: id, version: id })
}

function formatTime(value: string) {
  return new Date(value).toLocaleString()
}

onMounted(() => { void loadPage() })
</script>

<template>
  <div class="source-picker">
    <template v-if="type === 'COMMENT'">
      <label>选择任务评论
        <select :value="objectId" :disabled="busy" @change="chooseComment">
          <option value="">请选择</option>
          <option v-if="comment && !comments?.items.some(item => item.id === comment?.id)" :value="comment.id">
            {{ comment.contentMarkdown.slice(0, 80) }}
          </option>
          <option v-for="item in comments?.items" :key="item.id" :value="item.id">{{ item.contentMarkdown.slice(0, 80) }}</option>
        </select>
      </label>
      <label v-if="comment">选择固定评论版本
        <select :value="version" :disabled="busy" @change="chooseRevision">
          <option value="">请选择</option>
          <option v-if="version && !revisions?.items.some(item => item.id === version)" :value="version">已选版本</option>
          <option v-for="item in revisions?.items" :key="item.id" :value="item.id">
            v{{ item.revisionNo }} · {{ formatTime(item.createdAt) }}
          </option>
        </select>
      </label>
      <div v-if="(revisions?.total ?? 0) > (revisions?.pageSize ?? 0)">
        <button type="button" :disabled="busy || revisions!.page === 1" @click="loadRevisions(revisions!.page - 1)">上一页评论版本</button>
        <button type="button" :disabled="busy || revisions!.page * revisions!.pageSize >= revisions!.total"
          @click="loadRevisions(revisions!.page + 1)">下一页评论版本</button>
      </div>
    </template>
    <label v-else>选择任务活动
      <select :value="objectId" :disabled="busy" @change="chooseActivity">
        <option value="">请选择</option>
        <option v-if="objectId && !activities?.items.some(item => item.id === objectId)" :value="objectId">已选活动</option>
        <option v-for="item in activities?.items" :key="item.id" :value="item.id">
          {{ handoverActivityNames[item.eventType] || item.eventType }} · {{ formatTime(item.createdAt) }}
        </option>
      </select>
    </label>
    <div class="actions">
      <button type="button" :disabled="busy" @click="loadPage(page?.page)">刷新来源列表</button>
      <template v-if="page && page.total > page.pageSize">
        <button type="button" :disabled="busy || page.page === 1" @click="loadPage(page.page - 1)">上一页来源</button>
        <button type="button" :disabled="busy || page.page * page.pageSize >= page.total" @click="loadPage(page.page + 1)">下一页来源</button>
      </template>
      <button v-if="type === 'COMMENT' && comment" type="button" :disabled="busy" @click="loadRevisions()">刷新评论版本</button>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-else-if="page && page.total === 0">暂无可选来源。</p>
  </div>
</template>

<style scoped>
.source-picker, label { display: grid; gap: .55rem; }
.actions { display: flex; flex-wrap: wrap; gap: .55rem; }
select, button { font: inherit; padding: .45rem .65rem; }
.error { color: #a52832; }
</style>
