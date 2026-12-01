<script setup lang="ts">
import { computed, ref } from 'vue'
import { ChevronLeft, ChevronRight, UserRound } from 'lucide-vue-next'
import type { TaskPage, TaskStatus } from '@/api/tasks'
import { taskStatusNames } from '@/api/tasks'
import TaskStatusBadge from '@/features/tasks/TaskStatusBadge.vue'
import { describeApiError } from '@/shared/api/http'

const props = defineProps<{
  columns: { taskStatus: TaskStatus; data?: TaskPage; isFetching: boolean; isPending: boolean; error: unknown; refetch: () => unknown }[]
  selectedId?: string
  memberName: (id: string | null) => string
}>()
const selectedLane = ref<TaskStatus>()
const activeLane = computed(() => props.columns.some(column => column.taskStatus === selectedLane.value)
  ? selectedLane.value : props.columns[0]?.taskStatus)
const empty = computed(() => props.columns.length > 0
  && props.columns.every(column => column.data?.total === 0 && !column.error && !column.isFetching))
const emit = defineEmits<{ open: [id: string]; paginate: [status: TaskStatus, page: number] }>()
</script>

<template>
  <div>
    <div v-if="columns.length > 1" class="lane-picker" role="group" aria-label="切换看板列">
      <button v-for="column in columns" :key="column.taskStatus" type="button" data-variant="quiet"
        :aria-pressed="activeLane === column.taskStatus" @click="selectedLane = column.taskStatus">
        {{ taskStatusNames[column.taskStatus] }}
      </button>
    </div>
    <div class="board" role="region" aria-label="任务看板" :tabindex="columns.length > 1 ? 0 : undefined"
      :data-single="columns.length === 1" :data-empty="empty">
      <section v-for="column in columns" :key="column.taskStatus" class="lane"
        :aria-label="taskStatusNames[column.taskStatus]" :aria-busy="column.isFetching"
        :data-active="activeLane === column.taskStatus">
        <header class="lane-heading">
          <h3><TaskStatusBadge :status="column.taskStatus" /></h3>
          <span v-if="column.data" class="count" :aria-label="`${column.data.total} 项任务`">{{ column.data.total }} 项</span>
        </header>
        <div v-if="column.error" class="lane-error">
          <p role="alert">{{ describeApiError(column.error) }}</p>
          <button type="button" :disabled="column.isFetching" @click="column.refetch()">重试读取</button>
        </div>
        <template v-if="column.isPending">
          <span role="status" class="visually-hidden">正在载入{{ taskStatusNames[column.taskStatus] }}的任务</span>
          <div v-for="row in 2" :key="row" class="skeleton" aria-hidden="true"></div>
        </template>
        <template v-else-if="column.data">
          <p v-if="!empty && !column.data.items.length" class="empty">暂无任务</p>
          <ul v-else-if="column.data.items.length">
            <li v-for="task in column.data.items" :key="task.id">
              <button type="button" class="card" :aria-expanded="task.id === selectedId" :data-task-trigger="task.id"
                @click="emit('open', task.id)">
                <span class="task-label">
                  <strong>{{ task.title }}</strong>
                  <small><UserRound :size="14" aria-hidden="true" /> {{ memberName(task.assigneeMemberId) }}</small>
                </span>
                <ChevronRight class="open-icon" :size="17" aria-hidden="true" />
              </button>
            </li>
          </ul>
          <nav v-if="column.data.total > column.data.pageSize" class="pagination"
            :aria-label="`${taskStatusNames[column.taskStatus]}分页`">
            <button type="button" data-variant="quiet" aria-label="上一页" :disabled="column.isFetching || column.data.page === 1"
              @click="emit('paginate', column.taskStatus, column.data.page - 1)"><ChevronLeft :size="18" aria-hidden="true" /></button>
            <span>第 {{ column.data.page }} 页</span>
            <button type="button" data-variant="quiet" aria-label="下一页"
              :disabled="column.isFetching || column.data.page * column.data.pageSize >= column.data.total"
              @click="emit('paginate', column.taskStatus, column.data.page + 1)"><ChevronRight :size="18" aria-hidden="true" /></button>
          </nav>
        </template>
      </section>
    </div>
    <slot v-if="empty" name="empty" />
  </div>
</template>

<style scoped>
.lane-picker { display: none; }
.board {
  display: grid;
  grid-auto-flow: column;
  grid-auto-columns: minmax(11rem, 1fr);
  align-items: stretch;
  gap: var(--space-3);
  overflow-x: auto;
  padding: var(--space-1) var(--space-1) var(--space-3);
  margin-inline: calc(-1 * var(--space-1));
  scroll-snap-type: x proximity;
  scroll-padding-inline: var(--space-1);
  scrollbar-color: var(--color-control-border) transparent;
  scrollbar-width: thin;
}
.board[data-single="true"] { grid-template-columns: minmax(0, 26rem); }
.lane {
  min-width: 0;
  min-height: 8rem;
  padding: var(--space-2);
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-overlay);
  background: var(--color-canvas);
  scroll-snap-align: start;
}
.board[data-empty="true"] .lane { min-height: 0; }
.lane-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
  padding: var(--space-1) var(--space-1) var(--space-2);
}
h3 { margin: 0; font-size: 0.875rem; }
.lane-heading :deep(.status) { font-size: 0.8125rem; }
.count, small, .empty, .pagination, .open-icon { color: var(--color-text-muted); }
.count, .pagination { font-variant-numeric: tabular-nums; }
.count { padding-inline: var(--space-1); font-size: .8125rem; font-weight: 650; }
.empty, .lane-error p { margin: var(--space-2) 0; }
.empty { padding: var(--space-1) var(--space-2); font-size: .8125rem; }
ul { display: grid; gap: var(--space-2); margin: 0; padding: 0; list-style: none; }
.card {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  align-items: center;
  width: 100%;
  min-height: 4.25rem;
  gap: var(--space-2);
  border-color: var(--color-divider);
  border-radius: var(--radius-control);
  padding: var(--space-2) var(--space-3);
  text-align: start;
  overflow-wrap: anywhere;
}
.card:hover { border-color: var(--color-control-border); background: var(--color-surface); }
.card[aria-expanded="true"] { background: var(--color-selected); border-color: var(--color-accent); }
.task-label { min-width: 0; display: grid; gap: var(--space-1); }
.card strong { font-weight: 650; }
small { display: inline-flex; align-items: center; gap: var(--space-1); font-size: 0.75rem; }
small :deep(svg) { flex: none; }
.pagination {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-1);
  margin-top: var(--space-2);
  border-top: 1px solid var(--color-divider);
  font-size: .8125rem;
}
.pagination button { width: 2.75rem; padding-inline: 0; }
.pagination button:disabled { opacity: .48; }
@media (max-width: 767px) {
  .lane-picker {
    display: grid;
    grid-template-columns: repeat(6, minmax(0, 1fr));
    gap: 2px;
    padding: 2px;
    margin-bottom: var(--space-2);
    border-radius: var(--radius-control);
    background: var(--color-canvas);
  }
  .lane-picker button { padding-inline: 0; min-width: 0; font-size: .75rem; color: var(--color-text-muted); }
  .lane-picker button[aria-pressed="true"] { color: var(--color-accent); background: var(--color-selected); font-weight: 650; }
  .board, .board[data-single="true"] { display: block; padding: 0 0 var(--space-3); margin: 0; }
  .lane:not([data-active="true"]) { display: none; }
  .board:not([data-single="true"]) .lane-heading { justify-content: flex-end; }
  .board:not([data-single="true"]) .lane-heading h3 { display: none; }
}
</style>
