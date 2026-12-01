<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { ChevronRight, Folder, Plus, Search } from 'lucide-vue-next'
import type { Project, Workspace } from '@/api/directory'

const props = defineProps<{ workspace?: Workspace; projects: Project[]; loading: boolean; saving: boolean }>()
const emit = defineEmits<{ create: [name: string, goal: string] }>()
const creating = ref(false)
const search = ref('')
const name = ref('')
const goal = ref('')
const form = ref<HTMLFormElement>()
const visibleProjects = computed(() => {
  const query = search.value.trim().toLocaleLowerCase()
  return props.projects.filter((project) => project.name.toLocaleLowerCase().includes(query))
})

watch(() => props.workspace?.id, () => {
  search.value = ''
  name.value = ''
  goal.value = ''
  creating.value = false
})

async function openForm() {
  creating.value = true
  await nextTick()
  form.value?.querySelector('input')?.focus()
}
</script>

<template>
  <section aria-labelledby="projects-title" class="directory" :aria-busy="loading">
    <header class="directory-heading">
      <div>
        <h1 id="projects-title">项目</h1>
        <p v-if="workspace">{{ workspace.name }}</p>
      </div>
      <button v-if="workspace && !creating" type="button" data-variant="primary" @click="openForm">
        <Plus :size="17" aria-hidden="true" /> 新建项目
      </button>
    </header>
    <form v-if="creating && workspace" ref="form" class="create-project" @submit.prevent="emit('create', name.trim(), goal.trim())">
      <h2>新建项目</h2>
      <label>项目名称 <input v-model="name" required maxlength="120"></label>
      <label>项目目标 <textarea v-model="goal" required maxlength="60000" rows="3"></textarea></label>
      <div class="actions">
        <button type="button" data-variant="quiet" :disabled="saving" @click="creating = false">取消</button>
        <button data-variant="primary" :disabled="saving || !name.trim() || !goal.trim()">创建项目</button>
      </div>
    </form>

    <div v-if="loading" aria-label="正在读取项目" role="status" class="skeleton"></div>
    <div v-else-if="!workspace" class="empty">
      <p>创建工作空间后，就可以在空间内管理项目。</p>
      <RouterLink :to="{ name: 'workspaces' }" class="button" data-variant="primary">创建空间</RouterLink>
    </div>
    <div v-else-if="!projects.length" class="empty">
      <p>当前空间暂无可访问的项目。</p>
    </div>
    <div v-else class="projects">
      <div v-if="projects.length > 5" class="search">
        <Search :size="16" aria-hidden="true" />
        <input v-model="search" type="search" aria-label="按项目名称搜索" placeholder="搜索项目">
      </div>
      <p v-if="!visibleProjects.length" class="empty">没有匹配的项目。</p>
      <ul v-else>
        <li v-for="project in visibleProjects" :key="project.id">
          <RouterLink :to="{ name: 'project-overview', params: { projectId: project.id } }" class="project-row">
            <span class="project-mark"><Folder :size="19" aria-hidden="true" /></span>
            <span class="project-description"><strong>{{ project.name }}</strong><span>{{ project.goal }}</span></span>
            <span v-if="project.status === 'ARCHIVED'" class="archived">已归档</span>
            <ChevronRight :size="17" class="row-arrow" aria-hidden="true" />
          </RouterLink>
        </li>
      </ul>
    </div>
  </section>
</template>

<style scoped>
.directory-heading, .actions { display: flex; flex-wrap: wrap; align-items: center; gap: var(--space-3); }
.directory-heading { justify-content: space-between; margin-bottom: var(--space-4); }
h1, h2, p { margin: 0; }
h1 { font-size: 1.5rem; }
h2 { font-size: 1rem; }
.directory-heading p { margin-top: var(--space-1); color: var(--color-text-muted); }
.create-project, .projects, .empty {
  border: 1px solid var(--color-divider);
  background: var(--color-surface);
  border-radius: var(--radius-overlay);
}
.create-project { display: grid; gap: var(--space-3); margin-bottom: var(--space-4); padding: var(--space-4); }
.create-project label { display: grid; gap: var(--space-1); font-weight: 600; }
.create-project :is(input, textarea) { font-weight: 400; }
.actions { justify-content: end; }
.search { display: flex; align-items: center; gap: var(--space-2); padding: var(--space-2) var(--space-4); color: var(--color-text-muted); }
.search input { flex: 1; min-width: 0; }
.projects ul { list-style: none; margin: 0; padding: 0; }
.projects li + li { border-top: 1px solid var(--color-divider); }
.project-row {
  display: flex; min-height: 4rem; align-items: center; gap: var(--space-3);
  padding: var(--space-3) var(--space-4); text-decoration: none; color: var(--color-text);
}
.project-row:hover { background: var(--color-canvas); }
.project-mark { display: grid; place-items: center; flex: 0 0 2.25rem; height: 2.25rem; border-radius: var(--radius-control); background: var(--color-selected); color: var(--color-accent); }
.project-description { display: grid; flex: 1; min-width: 0; }
.project-description strong { overflow-wrap: anywhere; font-weight: 650; }
.project-description > span { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: var(--color-text-muted); font-size: .8125rem; }
.archived, .row-arrow { flex: none; color: var(--color-text-muted); }
.archived { font-size: .75rem; }
.empty { padding: var(--space-4); color: var(--color-text-muted); }
.empty a { margin-top: var(--space-2); }
</style>
