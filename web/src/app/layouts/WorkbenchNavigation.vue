<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute } from 'vue-router'
import { Bell, ChevronDown, ChevronsUpDown, ClipboardList, Folder, FolderKanban, LogOut, Settings, UserRound } from 'lucide-vue-next'
import { PopoverContent, PopoverPortal, PopoverRoot, PopoverTrigger } from 'reka-ui'
import type { Project, Workspace } from '@/api/directory'
import { projectSections } from '@/features/projects/navigation'

const props = defineProps<{
  userName: string
  workspaces: Workspace[]
  workspace?: Workspace
  projects: Project[]
  signingOut: boolean
}>()
const emit = defineEmits<{ selectWorkspace: [id: string]; logout: [] }>()
const route = useRoute()
const workspaceOpen = ref(false)
const accountOpen = ref(false)
const activeProject = computed(() => typeof route.params.projectId === 'string' ? route.params.projectId : undefined)
const activeSection = computed(() => route.name === 'task-detail' ? 'project-tasks' : route.name)
const workspaceName = computed(() => props.workspace?.name ?? '工作空间')

function selectWorkspace(event: Event) {
  emit('selectWorkspace', (event.target as HTMLSelectElement).value)
  workspaceOpen.value = false
}
</script>

<template>
  <nav aria-label="工作台导航" class="navigation">
    <PopoverRoot v-model:open="workspaceOpen">
      <PopoverTrigger as-child>
        <button type="button" data-variant="quiet" class="workspace-trigger"
          :aria-label="`切换工作空间，当前 ${workspaceName}`">
          <span class="workspace-mark" aria-hidden="true">{{ workspace?.name.trim().slice(0, 1) || '空' }}</span>
          <span class="workspace-name">{{ workspaceName }}</span>
          <ChevronsUpDown :size="14" aria-hidden="true" />
        </button>
      </PopoverTrigger>
      <PopoverPortal>
        <PopoverContent as-child align="start" :side-offset="8" :collision-padding="12">
          <div class="nav-popover workspace-menu">
            <label for="workspace-selector">工作空间</label>
            <select id="workspace-selector" :value="workspace?.id ?? ''" :disabled="!workspaces.length" @change="selectWorkspace">
              <option v-if="!workspaces.length" value="">暂无空间</option>
              <option v-for="item in workspaces" :key="item.id" :value="item.id">{{ item.name }}</option>
            </select>
            <RouterLink :to="{ name: 'workspaces' }" @click="workspaceOpen = false">
              <Settings :size="16" aria-hidden="true" /> 空间设置
            </RouterLink>
          </div>
        </PopoverContent>
      </PopoverPortal>
    </PopoverRoot>

    <div class="personal-links">
      <RouterLink :to="{ name: 'notifications' }" :data-active="route.name === 'notifications'">
        <Bell :size="17" aria-hidden="true" /><span>通知</span>
      </RouterLink>
      <RouterLink :to="{ name: 'work-execution' }" :data-active="route.name === 'work-execution' || route.name === 'work-review'">
        <ClipboardList :size="17" aria-hidden="true" /><span>我的待办</span>
      </RouterLink>
    </div>

    <section class="projects" aria-label="当前空间项目">
      <RouterLink :to="{ name: 'projects' }" class="project-index" :data-active="route.name === 'projects'">
        <FolderKanban :size="17" aria-hidden="true" /><span>项目</span>
      </RouterLink>
      <ul v-if="projects.length" class="project-tree">
        <li v-for="item in projects" :key="item.id">
          <RouterLink :to="{ name: 'project-overview', params: { projectId: item.id } }"
            class="project-link" :data-current="item.id === activeProject">
            <Folder :size="16" aria-hidden="true" /><span>{{ item.name }}</span>
            <ChevronDown v-if="item.id === activeProject" :size="13" class="current-indicator" aria-hidden="true" />
          </RouterLink>
          <ul v-if="item.id === activeProject" class="project-sections">
            <li v-for="section in projectSections" :key="section.name">
              <RouterLink :to="{ name: section.name, params: { projectId: item.id } }" :data-active="activeSection === section.name">
                <component :is="section.icon" :size="15" aria-hidden="true" /> {{ section.label }}
              </RouterLink>
            </li>
          </ul>
        </li>
      </ul>
    </section>

    <PopoverRoot v-model:open="accountOpen">
      <PopoverTrigger as-child>
        <button type="button" class="account" data-variant="quiet" aria-label="账号">
          <UserRound :size="17" aria-hidden="true" /><span>{{ userName }}</span>
        </button>
      </PopoverTrigger>
      <PopoverPortal>
        <PopoverContent as-child align="end" :side-offset="8" :collision-padding="12">
          <div class="nav-popover account-popover">
            <p>{{ userName }}</p>
            <button type="button" data-variant="quiet" :disabled="signingOut" @click="emit('logout')">
              <LogOut :size="16" aria-hidden="true" /> 退出登录
            </button>
          </div>
        </PopoverContent>
      </PopoverPortal>
    </PopoverRoot>
  </nav>
</template>

<style scoped>
.navigation { display: flex; flex-direction: column; min-height: 100%; padding: var(--space-3); gap: var(--space-3); }
.workspace-trigger, .personal-links a, .project-index, .project-link, .project-sections a, .nav-popover a {
  display: flex; align-items: center; min-height: 2.25rem; gap: var(--space-2); border-radius: var(--radius-control);
}
.workspace-trigger { justify-content: start; min-height: 2.75rem; padding-inline: var(--space-2); color: var(--color-text); }
.workspace-mark {
  display: grid; place-items: center; flex: 0 0 1.75rem; height: 1.75rem;
  border-radius: 5px; background: var(--color-accent); color: white; font-weight: 650;
}
.workspace-name, .project-link span, .account span { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.workspace-name { flex: 1; text-align: start; font-weight: 650; }
.workspace-trigger > :deep(svg) { color: var(--color-text-muted); }
.navigation :deep(svg), .nav-popover :deep(svg) { flex: none; }
.personal-links { display: grid; gap: 2px; }
.navigation a, .nav-popover a { text-decoration: none; color: var(--color-text-muted); padding-inline: var(--space-2); }
.navigation a:hover, .workspace-trigger:hover, .account:hover { background: var(--color-surface); }
.navigation a[data-active="true"] { background: var(--color-selected); color: var(--color-accent); font-weight: 650; }
.projects { padding-top: var(--space-2); border-top: 1px solid var(--color-divider); min-width: 0; }
.project-index { font-weight: 650; }
.project-tree, .project-sections { list-style: none; margin: 0; padding: 0; }
.project-tree { margin-top: var(--space-1); display: grid; gap: 2px; }
.project-tree .project-link { padding-inline-start: var(--space-3); }
.project-link[data-current="true"] { color: var(--color-text); font-weight: 650; }
.current-indicator { margin-inline-start: auto; }
.project-sections { margin-inline-start: 1.25rem; padding-inline-start: var(--space-2); border-inline-start: 1px solid var(--color-divider); }
.project-sections a { min-height: 2rem; font-size: .8125rem; }
.account { justify-content: flex-start; margin-top: auto; color: var(--color-text-muted); }
.nav-popover {
  z-index: 7; width: min(18rem, calc(100vw - 1.5rem));
  max-height: min(32rem, var(--reka-popover-content-available-height, 32rem));
  overflow: auto; padding: var(--space-3); background: var(--color-surface);
  border: 1px solid var(--color-divider); border-radius: var(--radius-overlay); box-shadow: var(--shadow-overlay);
}
.workspace-menu { display: grid; gap: var(--space-2); }
.workspace-menu label { color: var(--color-text-muted); font-size: .8125rem; }
.workspace-menu select { width: 100%; }
.nav-popover a { min-height: 2.75rem; }
.nav-popover a:hover { background: var(--color-canvas); }
.account-popover { width: min(13rem, calc(100vw - 1.5rem)); }
.account-popover p { margin: 0 0 var(--space-2); font-weight: 650; overflow-wrap: anywhere; }
@media (max-width: 1023px) {
  .navigation { flex-direction: row; align-items: center; min-height: 3.25rem; padding: 0 var(--space-2); gap: 2px; }
  .workspace-trigger { flex: 1 1 8rem; min-width: 0; gap: var(--space-1); padding-inline: var(--space-1); }
  .workspace-mark { flex-basis: 1.5rem; height: 1.5rem; }
  .personal-links { display: flex; flex: none; }
  .personal-links a, .project-index, .account { min-height: 2.75rem; }
  .personal-links a, .project-index { white-space: nowrap; gap: var(--space-1); }
  .personal-links :deep(svg), .project-index :deep(svg) { display: none; }
  .projects { padding: 0; border: 0; }
  .project-tree, .account span { display: none; }
  .account { flex: none; min-width: 2.75rem; margin-top: 0; justify-content: center; padding: 0; }
}
@media (max-width: 359px) {
  .workspace-trigger > :deep(svg) { display: none; }
}
</style>
