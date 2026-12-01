<script setup lang="ts">
import { computed, watch } from 'vue'
import { useQuery } from '@tanstack/vue-query'
import { ClipboardList, RefreshCw } from 'lucide-vue-next'
import { useRoute, useRouter } from 'vue-router'
import { ApiError, describeApiError } from '@/shared/api/http'
import { getTaskDuties, taskStatusNames, type TaskDuty, type TaskResponsibility } from '@/api/tasks'
import { taskKeys } from '@/features/tasks/queryKeys'
import TaskStatusBadge from '@/features/tasks/TaskStatusBadge.vue'

const props = defineProps<{ responsibility: TaskResponsibility; userId: string; selectedId?: string }>()
const emit = defineEmits<{ sessionExpired: []; openTask: [task: TaskDuty] }>()
const route = useRoute()
const router = useRouter()
const executionStatuses = ['READY', 'IN_PROGRESS'] as const
const executionStatus = computed(() => route.query.status === 'IN_PROGRESS' ? 'IN_PROGRESS' : 'READY')
const reviewing = computed(() => props.responsibility === 'REVIEWER')
const title = computed(() => reviewing.value ? '待我确认' : '待我执行')
const refreshLabel = computed(() => reviewing.value ? '刷新待确认任务' : '刷新待执行任务')
const status = computed(() => reviewing.value ? 'IN_REVIEW' : executionStatus.value)
const requestedPage = computed(() => {
  const page = Number(typeof route.query.page === 'string' ? route.query.page : 1)
  return Number.isSafeInteger(page) && page > 0 && page <= 1_000_000 ? page : 1
})

const { data: page, error, isFetching, isPending, refetch } = useQuery({
  queryKey: computed(() => [...taskKeys.duties(props.userId), props.responsibility, status.value, requestedPage.value]),
  queryFn: async ({ signal }) => {
    const duty = props.responsibility
    const requestedStatus = status.value
    const result = await getTaskDuties(requestedPage.value, duty, requestedStatus, signal)
    const last = Math.max(1, Math.ceil(result.total / result.pageSize))
    return result.page > last ? getTaskDuties(last, duty, requestedStatus, signal) : result
  },
})

watch(error, (failure) => {
  if (failure instanceof ApiError && failure.status === 401) emit('sessionExpired')
})
watch(page, (value) => {
  if (value && value.page !== requestedPage.value) void changePage(value.page)
})

function changePage(value: number) {
  return router.replace({ name: route.name, query: { ...route.query, page: value === 1 ? undefined : String(value) } })
}

function chooseStatus(value: (typeof executionStatuses)[number]) {
  return router.replace({ name: route.name, query: { ...route.query, status: value === 'READY' ? undefined : value, page: undefined } })
}
</script>

<template>
  <section aria-labelledby="queue-title" :aria-busy="isFetching">
    <div class="queue-header">
      <h1 id="queue-title">我的待办</h1>
      <span class="scope-label">跨工作空间</span>
      <button type="button" data-variant="quiet" :aria-label="refreshLabel" :title="refreshLabel" :disabled="isFetching" @click="refetch()">
        <RefreshCw :size="16" aria-hidden="true" />
      </button>
    </div>
    <nav class="duties" aria-label="工作职责">
      <RouterLink :to="{ name: 'work-execution' }">待我执行</RouterLink>
      <RouterLink :to="{ name: 'work-review' }">待我确认</RouterLink>
    </nav>
    <div v-if="!reviewing" role="group" aria-label="执行任务状态" class="actions status">
      <button v-for="value in executionStatuses" :key="value" type="button"
        :aria-pressed="executionStatus === value" @click="chooseStatus(value)">{{ taskStatusNames[value] }}</button>
    </div>
    <div v-if="error" class="empty">
      <p role="alert">{{ describeApiError(error) }}</p>
      <button type="button" @click="refetch()">重试读取</button>
    </div>
    <div v-if="isPending">
      <p role="status" class="visually-hidden">正在读取{{ title }}的任务…</p>
      <div v-for="row in 3" :key="row" class="skeleton" aria-hidden="true"></div>
    </div>
    <div v-if="page && !page.items.length" class="empty empty-queue">
      <span class="empty-mark"><ClipboardList :size="20" aria-hidden="true" /></span>
      <div>
        <p>暂无{{ reviewing ? '待你确认' : taskStatusNames[executionStatus] }}的任务。</p>
        <RouterLink :to="{ name: 'projects' }">查看当前空间的项目</RouterLink>
      </div>
    </div>
    <ul v-else-if="page" class="tasks">
      <li v-for="item in page.items" :key="item.taskId" :data-selected="item.taskId === selectedId">
        <button type="button" data-variant="quiet" :data-task-trigger="item.taskId"
          :aria-expanded="item.taskId === selectedId" @click="emit('openTask', item)">
          <span class="task-label"><strong>{{ item.taskTitle }}</strong><span>{{ item.projectName }}</span></span>
          <TaskStatusBadge :status="item.taskStatus" />
        </button>
      </li>
    </ul>
    <nav v-if="page && (page.page > 1 || page.total > page.pageSize)" class="actions pagination" aria-label="任务分页">
      <button type="button" :disabled="isFetching || page.page === 1" @click="changePage(page.page - 1)">上一页</button>
      <span>第 {{ page.page }} 页</span>
      <button type="button" :disabled="isFetching || page.page * page.pageSize >= page.total"
        @click="changePage(page.page + 1)">下一页</button>
    </nav>
  </section>
</template>

<style scoped>
.queue-header, .actions, .tasks button { display: flex; align-items: center; gap: var(--space-3); }
.queue-header { flex-wrap: wrap; margin-bottom: var(--space-3); }
.queue-header button { margin-inline-start: auto; }
.scope-label { color: var(--color-text-muted); font-size: .8125rem; }
h1 { margin: 0; font-size: 1.5rem; }
.duties { display: flex; border-radius: var(--radius-control); background: var(--color-surface); align-items: center; gap: var(--space-3); border-bottom: 1px solid var(--color-divider); margin-bottom: var(--space-4); }
.duties a { display: inline-flex; align-items: center; min-height: 2.75rem; padding-inline: var(--space-2); text-decoration: none; color: var(--color-text-muted); border-bottom: 2px solid transparent; }
.duties a.router-link-active { color: var(--color-accent); font-weight: 650; border-bottom-color: var(--color-accent); }
.actions { flex-wrap: wrap; }
.status { margin-block-end: var(--space-4); }
.tasks { list-style: none; padding: 0; margin: 0; background: var(--color-surface); border: 1px solid var(--color-divider); border-radius: var(--radius-overlay); }
.tasks li + li { border-block-start: 1px solid var(--color-divider); }
.tasks li[data-selected="true"] { background: var(--color-selected); }
.tasks button { width: 100%; min-height: 3.25rem; justify-content: space-between; text-align: start; }
.task-label { min-width: 0; overflow-wrap: anywhere; }
.task-label span { display: block; color: var(--color-text-muted); font-size: 0.8125rem; }
.empty { border: 1px solid var(--color-divider); border-radius: var(--radius-overlay); background: var(--color-surface); padding: var(--space-4); color: var(--color-text-muted); }
.empty-queue { display: flex; align-items: center; gap: var(--space-3); }
.empty-mark { display: grid; place-items: center; flex: 0 0 2.5rem; height: 2.5rem; border-radius: var(--radius-control); background: var(--color-selected); color: var(--color-accent); }
.empty a { display: inline-block; margin-top: var(--space-1); }
.empty p { margin: 0; }
.pagination { justify-content: flex-end; margin-top: var(--space-4); }
</style>
