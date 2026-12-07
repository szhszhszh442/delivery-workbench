<script setup lang="ts">
import { nextTick, onMounted, ref } from 'vue'
import { ApiError, describeApiError } from '@/shared/api/http'
import { getNotifications, markNotificationRead, type InboxNotification, type NotificationPage } from '../api/notifications'

defineProps<{ disabled: boolean }>()
const emit = defineEmits<{ sessionExpired: []; openTask: [notification: InboxNotification] }>()
const page = ref<NotificationPage>()
const unreadOnly = ref(false)
const busy = ref(false)
const error = ref('')
const refreshButton = ref<HTMLButtonElement>()
let accessRevision = 0

const kindLabels: Record<string, string> = {
  SUBMISSION_CREATED: '有成果待确认',
  SUBMISSION_COMPLETED: '任务已完成',
  SUBMISSION_APPROVED: '成果已通过',
  SUBMISSION_RETURNED: '成果已退回',
  SUBMISSION_WITHDRAWN: '成果已撤回',
  TASK_CANCELLED: '任务已取消',
  TASK_REOPENED: '任务已重新打开',
  TASK_RESTORED: '已取消任务已恢复',
  TASK_DOCUMENT_REFERENCE_ADDED: '添加了任务文档依据',
  TASK_DOCUMENT_REFERENCE_REMOVED: '移除了任务文档依据',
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
    } else {
      error.value = describeApiError(failure, '暂时无法读取通知，请重试')
    }
  } finally {
    busy.value = false
  }
}

async function load(next = 1): Promise<void> {
  const revision = accessRevision
  const result = await getNotifications(next, unreadOnly.value)
  const lastPage = Math.max(1, Math.ceil(result.total / result.pageSize))
  const updated = next > lastPage ? await getNotifications(lastPage, unreadOnly.value) : result
  if (revision !== accessRevision) return load(next)
  page.value = updated
}

function removeNotices(matches: (item: InboxNotification) => boolean) {
  const current = page.value
  if (!current) return false
  const remaining = current.items.filter(item => !matches(item))
  const removed = current.items.length - remaining.length
  if (removed === 0) return false
  current.items = remaining
  current.total -= removed
  return true
}

function projectUnavailable(projectId: string) {
  accessRevision++
  removeNotices(item => item.projectId === projectId)
  void run(() => load(page.value?.page))
}

defineExpose({ projectUnavailable })

async function markRead(item: InboxNotification, trigger: EventTarget | null) {
  const hadFocus = document.activeElement === trigger
  let removed = false
  await run(async () => {
    try {
      const state = await markNotificationRead(item.id)
      item.readAt = state.readAt
    } catch (failure) {
      if (failure instanceof ApiError && failure.status === 404) {
        removed = removeNotices(candidate => candidate.id === item.id)
        await load(page.value?.page)
      }
      throw failure
    }
    if (unreadOnly.value) await load(page.value?.page)
  })
  if (removed && hadFocus) {
    await nextTick()
    if (document.activeElement === document.body) refreshButton.value?.focus()
  }
}

onMounted(() => run(() => load()))
</script>

<template>
  <section id="notification-inbox" aria-labelledby="notification-inbox-title" :aria-busy="busy" class="inbox">
    <div class="actions">
      <h2 id="notification-inbox-title">站内通知</h2>
      <label><input v-model="unreadOnly" type="checkbox" :disabled="busy" @change="run(() => load())"> 只看未读</label>
      <button ref="refreshButton" type="button" :disabled="busy" @click="run(() => load())">刷新通知</button>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="page && !page.items.length">{{ unreadOnly ? '没有未读通知。' : '暂无通知。' }}</p>
    <ul v-else-if="page" class="notifications">
      <li v-for="item in page.items" :key="item.id" class="notification">
        <strong>{{ kindLabels[item.kind] ?? '项目有更新' }}</strong>
        <span v-if="item.readAt === null" class="unread">未读</span>
        <p>{{ item.projectName }}<span v-if="item.taskTitle"> · {{ item.taskTitle }}</span></p>
        <div class="actions">
          <time :datetime="item.createdAt">{{ new Date(item.createdAt).toLocaleString() }}</time>
          <button v-if="item.taskId" type="button" :disabled="disabled || busy" @click="emit('openTask', item)">查看任务</button>
          <button v-if="item.readAt === null" type="button" :disabled="busy"
            @click="markRead(item, $event.currentTarget)">标为已读</button>
        </div>
      </li>
    </ul>
    <div v-if="page && page.total > page.pageSize" class="actions">
      <button type="button" :disabled="busy || page.page === 1" @click="run(() => load(page!.page - 1))">上一页</button>
      <span>第 {{ page.page }} 页</span>
      <button type="button" :disabled="busy || page.page * page.pageSize >= page.total"
        @click="run(() => load(page!.page + 1))">下一页</button>
    </div>
  </section>
</template>

<style scoped>
.inbox {
  max-width: 78rem;
  box-sizing: border-box;
  margin: 0 auto 1rem;
  padding: 1.2rem;
  background: white;
  border: 1px solid #dce3ec;
  border-radius: 0.8rem;
}
h2 { font-size: 1.25rem; margin: 0; }
.actions { display: flex; align-items: center; flex-wrap: wrap; gap: 0.65rem; }
button { font: inherit; padding: 0.45rem 0.65rem; cursor: pointer; }
button:disabled { cursor: default; }
.notifications { list-style: none; padding: 0; overflow-wrap: anywhere; }
.notification { padding: 0.8rem 0; border-bottom: 1px solid #dce3ec; }
.notification p { margin: 0.25rem 0; color: #465568; }
.notification time { font-size: 0.875rem; color: #465568; }
.unread { margin-left: 0.55rem; font-size: 0.875rem; color: #234c84; }
.error { color: #a52832; }
</style>
