<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useQuery } from '@tanstack/vue-query'
import { ArrowUpRight, RefreshCw } from 'lucide-vue-next'
import { useRoute, useRouter } from 'vue-router'
import { getProjectTaskOverview, taskStatuses } from '@/api/tasks'
import { taskKeys } from '@/features/tasks/queryKeys'
import TaskStatusBadge from '@/features/tasks/TaskStatusBadge.vue'
import { ApiError, describeApiError } from '@/shared/api/http'
import Disclosure from '@/shared/ui/Disclosure.vue'

const props = defineProps<{ projectId: string; userId: string; checkingProject: boolean }>()
const emit = defineEmits<{ openBlockers: [taskId: string]; sessionExpired: []; checkProject: [] }>()
const route = useRoute()
const router = useRouter()
const requestedPage = computed(() => {
  const value = Number(typeof route.query.blockersPage === 'string' ? route.query.blockersPage : 1)
  return Number.isSafeInteger(value) && value > 0 && value <= 1_000_000 ? value : 1
})
const blockersOpen = ref(requestedPage.value > 1 || route.query.section === 'blockers')
const { data, error, isFetching, isPending, refetch } = useQuery({
  queryKey: computed(() => [...taskKeys.project(props.userId, props.projectId), 'overview', requestedPage.value]),
  queryFn: async ({ signal }) => {
    const page = requestedPage.value
    const result = await getProjectTaskOverview(props.projectId, page, signal)
    const last = Math.max(1, Math.ceil(result.openBlockers.total / result.openBlockers.pageSize))
    return result.openBlockers.page > last ? getProjectTaskOverview(props.projectId, last, signal) : result
  },
})
const blockers = computed(() => data.value?.openBlockers)
const counts = computed(() => new Map(data.value?.statusCounts.map(({ status, count }) => [status, count])))
const total = computed(() => data.value?.statusCounts.reduce((sum, item) => sum + item.count, 0) ?? 0)
const done = computed(() => counts.value.get('DONE') ?? 0)
const segments = computed(() => taskStatuses.flatMap((status) => {
  const count = counts.value.get(status) ?? 0
  return count ? [{ status, count }] : []
}))

watch(error, (failure) => {
  if (!(failure instanceof ApiError)) return
  if (failure.status === 401) emit('sessionExpired')
  if (failure.status === 403 || failure.status === 404) emit('checkProject')
})
watch(blockers, (page) => {
  if (page && page.page !== requestedPage.value) void changePage(page.page)
})

function refreshOverview() {
  emit('checkProject')
  void refetch()
}

function changePage(page: number) {
  return router.replace({
    name: 'project-overview', params: { projectId: props.projectId },
    query: { ...route.query, blockersPage: page > 1 ? String(page) : undefined },
  })
}
</script>

<template>
  <section class="overview" aria-labelledby="project-overview-title" :aria-busy="isFetching || checkingProject">
    <div class="heading">
      <h2 id="project-overview-title">交付进度</h2>
      <button type="button" data-variant="quiet" aria-label="刷新概览" title="刷新概览"
        :disabled="isFetching || checkingProject" @click="refreshOverview">
        <RefreshCw :size="16" aria-hidden="true" />
      </button>
    </div>
    <div v-if="error" class="read-error">
      <p role="alert">{{ describeApiError(error) }}</p>
      <button type="button" @click="refetch()">重试读取</button>
    </div>
    <div v-if="isPending" class="skeleton" role="status">
      <span class="visually-hidden">正在读取项目概览…</span>
    </div>
    <div v-if="data" class="overview-content">
      <div v-if="total" class="progress-summary">
        <RouterLink class="completed" :to="{ name: 'project-tasks', params: { projectId }, query: { status: 'DONE' } }"
          aria-label="查看已完成任务"><strong>{{ done }} / {{ total }}</strong><span>已完成</span></RouterLink>
        <div class="distribution" role="img" :aria-label="`已完成 ${done} 项，共 ${total} 项`">
          <span v-for="segment in segments" :key="segment.status" :data-status="segment.status"
            :style="{ flexGrow: segment.count }"></span>
        </div>
        <nav class="counts" aria-label="按任务状态查看">
          <RouterLink v-for="status in taskStatuses" :key="status"
            :to="{ name: 'project-tasks', params: { projectId }, query: { status } }">
            <TaskStatusBadge :status="status" /><strong>{{ counts.get(status) ?? 0 }}</strong>
          </RouterLink>
        </nav>
      </div>
      <p v-else class="empty">项目还没有任务。</p>
      <div v-if="blockers?.total" class="overview-disclosures">
        <Disclosure v-if="blockers?.total" v-model:open="blockersOpen" title="未解决硬阻碍"
          :meta="`${blockers.total} 项`">
          <ul class="blockers">
            <li v-for="item in blockers.items" :key="item.id">
              <button type="button" data-variant="quiet" class="blocker"
                :data-task-trigger="item.taskId" @click="emit('openBlockers', item.taskId)">
                <span class="blocker-label"><strong>{{ item.taskTitle }}</strong><span>{{ item.reason }}</span></span>
                <TaskStatusBadge :status="item.taskStatus" />
                <ArrowUpRight :size="16" aria-hidden="true" />
              </button>
            </li>
          </ul>
          <nav v-if="blockers.page > 1 || blockers.total > blockers.pageSize" class="pagination" aria-label="硬阻碍分页">
            <button type="button" :disabled="isFetching || blockers.page === 1"
              @click="changePage(blockers.page - 1)">上一页</button>
            <span>第 {{ blockers.page }} 页</span>
            <button type="button" :disabled="isFetching || blockers.page * blockers.pageSize >= blockers.total"
              @click="changePage(blockers.page + 1)">下一页</button>
          </nav>
        </Disclosure>
      </div>
    </div>
  </section>
</template>

<style scoped>
.heading, .blocker, .pagination { display: flex; align-items: center; gap: var(--space-3); }
.heading { justify-content: space-between; }
h2 { margin: 0; font-size: 1.125rem; }
.overview-content { margin-top: var(--space-3); }
.progress-summary { display: grid; gap: var(--space-3); margin-bottom: var(--space-5); }
.completed { display: inline-flex; width: fit-content; align-items: baseline; gap: var(--space-2); text-decoration: none; }
.completed strong { font-size: 1.5rem; font-variant-numeric: tabular-nums; }
.completed span { color: var(--color-text-muted); }
.distribution { display: flex; gap: 2px; height: .625rem; overflow: hidden; border-radius: 999px; }
.distribution span { min-width: 3px; background: #a4b4bd; }
.distribution [data-status="DRAFT"] { background: #c7d0d5; }
.distribution [data-status="IN_PROGRESS"] { background: var(--color-progress); }
.distribution [data-status="IN_REVIEW"] { background: #b47624; }
.distribution [data-status="DONE"] { background: var(--color-done); }
.distribution [data-status="CANCELLED"] { background: #6a7780; }
.overview-disclosures { border-top: 1px solid var(--color-divider); }
.counts {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(6.5rem, 1fr));
  gap: var(--space-2);
  align-items: stretch;
}
.counts a {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
  padding: var(--space-2);
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-control);
  color: var(--color-text);
  text-decoration: none;
  font-variant-numeric: tabular-nums;
}
.counts a:hover { border-color: var(--color-accent); background: var(--color-nav); }
.pagination, .empty, .blocker-label span { color: var(--color-text-muted); }
.empty, .read-error { padding-block: var(--space-3); }
.blockers { margin: var(--space-2) 0 0; padding: 0; list-style: none; border-block-start: 1px solid var(--color-divider); }
.blockers li { border-block-end: 1px solid var(--color-divider); }
.blocker { width: 100%; text-align: start; justify-content: space-between; padding-block: var(--space-2); }
.blocker-label { flex: 1; min-width: 0; overflow-wrap: anywhere; }
.blocker-label span { display: block; font-size: 0.8125rem; white-space: pre-wrap; }
.blocker :deep(svg) { flex: none; color: var(--color-accent); }
.pagination { justify-content: flex-end; margin-block: var(--space-3); }
</style>
