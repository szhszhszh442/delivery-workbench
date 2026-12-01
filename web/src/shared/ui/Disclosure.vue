<script setup lang="ts">
import { ChevronDown } from 'lucide-vue-next'

defineProps<{ title: string; meta?: string }>()
const open = defineModel<boolean>('open', { default: false })
</script>

<template>
  <details class="disclosure" :open="open" @toggle="open = ($event.currentTarget as HTMLDetailsElement).open">
    <summary>
      <span>{{ title }}</span>
      <span v-if="meta" class="disclosure-meta">{{ meta }}</span>
      <ChevronDown :size="17" class="disclosure-chevron" aria-hidden="true" />
    </summary>
    <div class="disclosure-content"><slot /></div>
  </details>
</template>

<style scoped>
.disclosure { min-width: 0; border-bottom: 1px solid var(--color-divider); }
summary {
  display: flex;
  align-items: center;
  min-height: 3rem;
  padding: var(--space-2) var(--space-3);
  gap: var(--space-2);
  color: var(--color-text);
  font-weight: 600;
  cursor: pointer;
  list-style: none;
}
summary::-webkit-details-marker { display: none; }
summary:hover { background: var(--color-canvas); }
summary:focus-visible { outline-offset: -2px; }
.disclosure-meta { color: var(--color-text-muted); font-weight: 400; font-size: .8125rem; }
.disclosure-chevron { margin-inline-start: auto; flex: none; color: var(--color-text-muted); }
.disclosure[open] > summary .disclosure-chevron { transform: rotate(180deg); }
.disclosure-content { padding: var(--space-2) var(--space-3) var(--space-4); min-width: 0; }
</style>
