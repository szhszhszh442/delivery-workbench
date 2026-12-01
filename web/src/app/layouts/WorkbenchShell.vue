<script setup lang="ts">
defineProps<{ hasDetail: boolean }>()
</script>

<template>
  <div class="shell">
    <a href="#work-content" class="skip">跳到主要内容</a>
    <header class="app-navigation"><slot name="navigation" /></header>
    <main id="work-content" class="workspace" tabindex="-1">
      <div v-show="!hasDetail" class="work-list"><div class="page"><slot /></div></div>
      <div v-if="hasDetail" class="detail-region"><div class="detail-page"><slot name="detail" /></div></div>
    </main>
  </div>
</template>

<style scoped>
.shell {
  display: grid;
  grid-template: minmax(0, 1fr) / var(--sidebar-width) minmax(0, 1fr);
  height: 100dvh;
  background: var(--color-canvas);
}
.app-navigation { min-width: 0; min-height: 0; overflow: auto; background: var(--color-nav); border-inline-end: 1px solid var(--color-divider); }
.workspace { display: grid; grid-template: minmax(0, 1fr) / minmax(0, 1fr); min-width: 0; min-height: 0; outline: none; }
.work-list, .detail-region { min-width: 0; min-height: 0; overflow: auto; }
.page, .detail-page { width: 100%; max-width: 90rem; padding: var(--space-5); }
.detail-page { max-width: 72rem; }
.skip { position: fixed; inset: var(--space-2) auto auto var(--space-2); z-index: 8; transform: translateY(-200%); padding: var(--space-2); background: var(--color-surface); }
.skip:focus { transform: none; }
@media (max-width: 1023px) {
  .shell { grid-template: auto minmax(0, 1fr) / minmax(0, 1fr); }
  .app-navigation { background: var(--color-surface); border-inline-end: 0; border-bottom: 1px solid var(--color-divider); }
  .page { padding: var(--space-4); }
  .detail-page { padding: var(--space-3); }
}
</style>
