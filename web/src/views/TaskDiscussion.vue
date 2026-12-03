<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { ApiError, describeApiError, request } from '@/shared/api/http'
import { createCommandSender } from '@/shared/api/commands'
import type { CommentPage, CommentRevision, CommentRevisionSummary, TaskComment } from '../api/comments'
import type { Project, ProjectMember } from '../api/directory'

const props = defineProps<{ project: Project; taskId: string; userId: string; members: ProjectMember[] }>()
const emit = defineEmits<{ sessionExpired: []; checkAccess: []; draftChange: [dirty: boolean] }>()
const path = `/projects/${props.project.id}/comments`
const command = createCommandSender()
const page = ref<CommentPage<TaskComment>>()
const editor = ref<HTMLTextAreaElement>()
const draft = ref('')
const target = ref<{ mode: 'reply' | 'edit'; comment: TaskComment }>()
const error = ref('')
const busy = ref(false)
const conflict = ref(false)
const latest = ref<TaskComment>()
const parentPreview = ref<{ replyId: string; comment: TaskComment }>()
const history = ref<{ commentId: string; page: CommentPage<CommentRevisionSummary>; revision?: CommentRevision }>()

const canWrite = computed(() => props.project.status === 'ACTIVE' && props.project.currentRole !== 'OBSERVER')
const memberId = computed(() => props.members.find((member) => member.user.id === props.userId)?.id)
const drafting = computed(() => target.value !== undefined || draft.value.trim() !== '')
watch(() => canWrite.value && drafting.value, (dirty) => emit('draftChange', dirty), { immediate: true })

function memberName(id: string) {
  return props.members.find((member) => member.id === id)?.user.displayName ?? `成员 #${id}`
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
      error.value = describeApiError(failure, '暂时无法连接后端，请重试')
      if (failure instanceof ApiError && failure.code === 'VERSION_CONFLICT') conflict.value = true
      if (failure instanceof ApiError && (failure.status === 403 || failure.status === 404)) emit('checkAccess')
    }
  } finally {
    busy.value = false
  }
}

async function loadPage(next = 1) {
  page.value = await request(`${path}?taskId=${props.taskId}&page=${next}`)
  if (!page.value!.items.some((item) => item.id === parentPreview.value?.replyId)) parentPreview.value = undefined
  if (!page.value!.items.some((item) => item.id === history.value?.commentId)) history.value = undefined
}

async function start(mode: 'reply' | 'edit', comment: TaskComment) {
  target.value = { mode, comment }
  draft.value = mode === 'edit' ? comment.contentMarkdown : ''
  error.value = ''
  await nextTick()
  editor.value?.focus()
}

function clearDraft() {
  draft.value = ''
  target.value = undefined
  conflict.value = false
  latest.value = undefined
  error.value = ''
}

function save() {
  if (!canWrite.value || !draft.value.trim() || conflict.value) return
  return run(async () => {
    const selected = target.value
    if (selected?.mode === 'edit') {
      const base = selected.comment
      await command(`${path}/${base.id}/revisions`, {
        expectedVersion: base.version, baseRevisionId: base.revisionId, contentMarkdown: draft.value,
      })
      if (history.value?.commentId === base.id) history.value = undefined
    } else {
      await command(path, {
        taskId: props.taskId, parentCommentId: selected?.comment.id ?? null, contentMarkdown: draft.value,
      })
    }
    clearDraft()
    await loadPage(selected?.mode === 'edit' ? page.value?.page : 1)
  })
}

function compareLatest() {
  const selected = target.value
  if (selected?.mode === 'edit') {
    return run(async () => { latest.value = await request(`${path}/${selected.comment.id}`) })
  }
}

function adoptLatest() {
  if (latest.value) {
    target.value = { mode: 'edit', comment: latest.value }
    latest.value = undefined
    conflict.value = false
  }
}

function toggleParent(reply: TaskComment) {
  if (parentPreview.value?.replyId === reply.id) {
    parentPreview.value = undefined
  } else if (reply.parentCommentId) {
    return run(async () => {
      const comment = await request<TaskComment>(`${path}/${reply.parentCommentId}`)
      parentPreview.value = { replyId: reply.id, comment }
    })
  }
}

function loadHistory(commentId: string, next = 1) {
  return run(async () => {
    const result = await request<CommentPage<CommentRevisionSummary>>(`${path}/${commentId}/revisions?page=${next}`)
    history.value = { commentId, page: result }
  })
}

function openRevision(revision: CommentRevisionSummary) {
  const selected = history.value
  if (selected?.commentId === revision.commentId) {
    return run(async () => {
      selected.revision = await request(`${path}/${revision.commentId}/revisions/${revision.id}`)
    })
  }
}

onMounted(() => run(() => loadPage()))
</script>

<template>
  <section class="discussion" aria-labelledby="task-discussion-title" :aria-busy="busy">
    <div class="actions">
      <h5 id="task-discussion-title">任务讨论</h5>
      <button type="button" :disabled="busy" @click="run(() => loadPage())">刷新讨论</button>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="conflict" role="status">草稿已保留。请对照最新正文，再选择保存基准。</p>
    <form v-if="canWrite" class="composer" @submit.prevent="save">
      <label>
        <span v-if="target?.mode === 'reply'">回复 {{ memberName(target.comment.authorMemberId) }} 的留言 #{{ target.comment.id }}</span>
        <span v-else-if="target?.mode === 'edit'">修订留言 #{{ target.comment.id }}（基于第 {{ target.comment.version }} 版）</span>
        <span v-else>发言</span>
        <textarea ref="editor" v-model="draft" rows="4" maxlength="6000" required :disabled="busy" />
      </label>
      <div class="actions">
        <button :disabled="busy || conflict || !draft.trim()">
          {{ target?.mode === 'edit' ? '保存修订' : target?.mode === 'reply' ? '发送回复' : '发布留言' }}
        </button>
        <button v-if="target" type="button" :disabled="busy" @click="clearDraft">取消</button>
        <button v-if="conflict" type="button" :disabled="busy" @click="compareLatest">打开最新版本</button>
      </div>
      <div v-if="latest" class="preview">
        <strong>当前第 {{ latest.version }} 版</strong>
        <p class="markdown">{{ latest.contentMarkdown }}</p>
        <button type="button" :disabled="busy" @click="adoptLatest">采用此版本为基准</button>
      </div>
    </form>

    <p v-if="page && !page.items.length">还没有留言。</p>
    <ul v-else-if="page" class="comments">
      <li v-for="comment in page.items" :key="comment.id" class="comment">
        <div class="comment-meta">
          <strong>{{ memberName(comment.authorMemberId) }}</strong> · #{{ comment.id }} ·
          <time :datetime="comment.createdAt">{{ new Date(comment.createdAt).toLocaleString() }}</time>
          <span v-if="comment.version > 1"> · 已修订（第 {{ comment.version }} 版）</span>
        </div>
        <button v-if="comment.parentCommentId" type="button" :disabled="busy"
          :aria-expanded="parentPreview?.replyId === comment.id" @click="toggleParent(comment)">
          回复自留言 #{{ comment.parentCommentId }}
        </button>
        <div v-if="parentPreview?.replyId === comment.id" class="preview">
          <strong>{{ memberName(parentPreview.comment.authorMemberId) }} · 当前第 {{ parentPreview.comment.version }} 版</strong>
          <p class="markdown">{{ parentPreview.comment.contentMarkdown }}</p>
        </div>
        <p class="markdown">{{ comment.contentMarkdown }}</p>
        <div class="actions">
          <button v-if="canWrite" type="button" :disabled="busy || drafting" @click="start('reply', comment)">回复</button>
          <button v-if="canWrite && comment.authorMemberId === memberId" type="button" :disabled="busy || drafting"
            @click="start('edit', comment)">修订</button>
          <button v-if="history?.commentId === comment.id" type="button" :disabled="busy" @click="history = undefined">
            收起历史
          </button>
          <button v-else type="button" :disabled="busy" @click="loadHistory(comment.id)">版本历史</button>
        </div>
        <div v-if="history?.commentId === comment.id" class="preview">
          <ul class="revisions">
            <li v-for="revision in history.page.items" :key="revision.id">
              <button type="button" :disabled="busy" :aria-pressed="history.revision?.id === revision.id"
                @click="openRevision(revision)">查看第 {{ revision.revisionNo }} 版</button>
              <span> {{ memberName(revision.editorMemberId) }} · {{ new Date(revision.createdAt).toLocaleString() }}</span>
            </li>
          </ul>
          <div v-if="history.page.total > history.page.pageSize" class="actions">
            <button type="button" :disabled="busy || history.page.page === 1"
              @click="loadHistory(comment.id, history!.page.page - 1)">上一页版本</button>
            <button type="button" :disabled="busy || history.page.page * history.page.pageSize >= history.page.total"
              @click="loadHistory(comment.id, history!.page.page + 1)">下一页版本</button>
          </div>
          <div v-if="history.revision" class="preview">
            <strong>第 {{ history.revision.revisionNo }} 版正文</strong>
            <p class="markdown">{{ history.revision.contentMarkdown }}</p>
          </div>
        </div>
      </li>
    </ul>
    <div v-if="page && page.total > page.pageSize" class="actions">
      <button type="button" :disabled="busy || page.page === 1" @click="run(() => loadPage(page!.page - 1))">上一页留言</button>
      <span>第 {{ page.page }} 页</span>
      <button type="button" :disabled="busy || page.page * page.pageSize >= page.total"
        @click="run(() => loadPage(page!.page + 1))">下一页留言</button>
    </div>
  </section>
</template>

<style scoped>
.discussion { border-top: 1px solid #dce3ec; margin-block: 1rem; padding-top: 0.75rem; }
h5 { font-size: 1rem; margin: 0; }
.actions { display: flex; align-items: center; flex-wrap: wrap; gap: 0.6rem; }
.composer, .composer label { display: grid; gap: 0.55rem; }
.composer { margin-block: 0.75rem; max-width: 42rem; }
button, textarea { font: inherit; padding: 0.4rem 0.6rem; }
textarea { min-width: 0; resize: vertical; }
.comments, .revisions { display: grid; gap: 0.65rem; list-style: none; padding: 0; }
.comment, .preview { padding: 0.75rem; border: 1px solid #dce3ec; border-radius: 0.4rem; }
.comment-meta { margin-bottom: 0.4rem; color: #465568; }
.preview { margin-block: 0.6rem; background: #f5f8fb; }
.markdown { white-space: pre-wrap; overflow-wrap: anywhere; }
.error { color: #a52832; }
</style>
