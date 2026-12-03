<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { useQuery } from '@tanstack/vue-query'
import { getProjectStatusHistory } from '@/api/directory'
import { ApiError, describeApiError } from '@/shared/api/http'
import Disclosure from '@/shared/ui/Disclosure.vue'
import { projectStatusHistoryKey } from './queryKeys'

const props = defineProps<{ projectId: string; version: number; userId: string }>()
const emit = defineEmits<{ checkAccess: []; sessionExpired: [] }>()
const open = ref(false)
const page = ref(1)
const section = ref<HTMLElement>()
const dateFormat = new Intl.DateTimeFormat('zh-CN', { dateStyle: 'medium', timeStyle: 'medium' })
const { data, error, isFetching, isPending, refetch } = useQuery(computed(() => {
  const projectId = props.projectId
  const requestedPage = page.value
  return {
    enabled: open.value,
    queryKey: [...projectStatusHistoryKey(props.userId, projectId), props.version, requestedPage],
    queryFn: ({ signal }: { signal: AbortSignal }) => getProjectStatusHistory(projectId, requestedPage, signal),
  }
}))
const accessLost = computed(() => error.value instanceof ApiError && [401, 403, 404].includes(error.value.status))
const history = computed(() => accessLost.value ? undefined : data.value)
const pageCount = computed(() => history.value ? Math.max(1, Math.ceil(history.value.total / history.value.pageSize)) : 1)

watch(error, (failure) => {
  if (!(failure instanceof ApiError)) return
  if (failure.status === 401) emit('sessionExpired')
  if (failure.status === 403 || failure.status === 404) emit('checkAccess')
})

async function retry(event: MouseEvent) {
  const hadFocus = document.activeElement === event.currentTarget
  const result = await refetch()
  await nextTick()
  if (hadFocus && !result.isError && document.activeElement === document.body) section.value?.focus()
}

async function turnPage(next: number, event: MouseEvent) {
  const hadFocus = document.activeElement === event.currentTarget
  page.value = next
  await nextTick()
  if (hadFocus && document.activeElement === document.body) section.value?.focus()
}
</script>

<template>
  <Disclosure v-model:open="open" title="项目状态记录">
    <section v-if="open" ref="section" class="status-history" tabindex="-1" aria-label="归档与恢复记录" :aria-busy="isFetching">
      <div v-if="error">
        <p class="read-error" role="alert">{{ describeApiError(error, '暂时无法读取项目状态记录') }}</p>
        <button type="button" :disabled="isFetching" @click="retry">重试读取状态记录</button>
      </div>
      <p v-else-if="isPending" role="status">正在读取项目状态记录…</p>
      <p v-else-if="history && !history.items.length">暂无归档或恢复记录。</p>
      <ul v-if="history?.items.length" class="history-list" role="list">
        <li v-for="item in history.items" :key="item.id">
          <div class="history-entry">
            <strong>{{ item.eventType === 'PROJECT_ARCHIVED' ? '归档项目' : '恢复项目' }}</strong>
            <span v-if="item.actorName">{{ item.actorName }}</span>
            <time :datetime="item.createdAt">{{ dateFormat.format(new Date(item.createdAt)) }}</time>
          </div>
          <p>{{ item.reason }}</p>
        </li>
      </ul>
      <div v-if="history && pageCount > 1" class="history-pages" role="group" aria-label="项目状态记录分页">
        <button type="button" aria-label="上一页状态记录" :disabled="isFetching || page <= 1" @click="turnPage(page - 1, $event)">上一页</button>
        <span>第 {{ page }} / {{ pageCount }} 页</span>
        <button type="button" aria-label="下一页状态记录" :disabled="isFetching || page >= pageCount" @click="turnPage(page + 1, $event)">下一页</button>
      </div>
    </section>
  </Disclosure>
</template>

<style scoped>
.status-history { max-width: 42rem; }
.history-list { margin: 0; padding: 0; list-style: none; }
.history-list li { padding-block: var(--space-2); border-bottom: 1px solid var(--color-divider); }
.history-list li:last-child { border-bottom: 0; }
.history-list p { margin: var(--space-1) 0 0; white-space: pre-wrap; }
.history-entry, .history-pages { display: flex; flex-wrap: wrap; align-items: center; gap: var(--space-2) var(--space-3); }
.history-entry span, .history-entry time { color: var(--color-text-muted); overflow-wrap: anywhere; }
.history-pages { margin-top: var(--space-2); }
.read-error { color: var(--color-error); }
</style>
