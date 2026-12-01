<script setup lang="ts">
import { taskStatusNames, type TaskStatus } from '@/api/tasks'

defineProps<{ status: TaskStatus }>()
</script>

<template>
  <span class="status" :data-status="status">{{ taskStatusNames[status] }}</span>
</template>

<style scoped>
.status {
  display: inline-block;
  width: max-content;
  padding: 0.125rem var(--space-2);
  border-radius: 999px;
  background: var(--color-nav);
  color: var(--color-text-muted);
  font-size: 0.75rem;
  font-weight: 600;
  white-space: nowrap;
}
.status[data-status="IN_PROGRESS"] { color: var(--color-progress); background: var(--color-progress-bg); }
.status[data-status="IN_REVIEW"] { color: var(--color-review); background: var(--color-review-bg); }
.status[data-status="DONE"] { color: var(--color-done); background: var(--color-done-bg); }
</style>
