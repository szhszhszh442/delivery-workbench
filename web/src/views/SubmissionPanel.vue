<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { ArrowUpRight, ChevronDown, ChevronRight, FileText, Link2, MessageSquareText, Plus } from 'lucide-vue-next'
import { ApiError, describeApiError, request } from '@/shared/api/http'
import { createCommandSender } from '@/shared/api/commands'
import Disclosure from '@/shared/ui/Disclosure.vue'
import { list, type ProjectMember } from '../api/directory'
import { documentsPath, type Revision } from '../api/documents'
import {
  submissionStatusNames, type MaterialKind, type Submission, type SubmissionMaterial,
  type SubmissionResult, type SubmissionSummary,
} from '../api/submissions'
import { taskStatusNames, type Task, type TaskStatus } from '../api/tasks'
import DocumentReferenceList from './DocumentReferenceList.vue'
import DocumentRevisionPicker from './DocumentRevisionPicker.vue'

interface MaterialDraft {
  key: string
  kind: MaterialKind
  label: string
  value: string
}

const violationLabels = {
  CHILD_INCOMPLETE: '未完成的子任务',
  PREDECESSOR_OPEN: '未完成的前置任务',
  HARD_BLOCKER: '未解决的硬阻碍',
} as const

interface GateViolation {
  reason: keyof typeof violationLabels
  objectId: string
  title?: string
  status?: TaskStatus | 'OPEN'
}

const props = defineProps<{ projectId: string; task: Task; taskPath: string; members: ProjectMember[];
  preferredSubmissionId?: string }>()
const emit = defineEmits<{ updated: [task?: Task]; sessionExpired: []; checkAccess: []; openTask: [id: string];
  openBlocker: [id: string]; selectSubmission: [id: string]; draftChange: [dirty: boolean] }>()
const command = createCommandSender()
const path = `${props.taskPath}/submissions`
const history = ref<SubmissionSummary[]>([])
const detail = ref<Submission>()
const summary = ref('')
const materials = ref<MaterialDraft[]>([materialDraft()])
const opinion = ref('')
const withdrawalReason = ref('')
const busy = ref(false)
const error = ref('')
const violations = ref<GateViolation[]>([])
const conflict = ref(false)
const preview = ref<{ materialId: string; revision: Revision }>()
const loading = ref(true)
const materialsOpen = ref(false)
const roundHeading = ref<HTMLElement>()
let focusSelectedRound = false
const active = computed(() => detail.value?.status === 'PENDING'
  && detail.value.id === props.task.currentSubmissionId)
const dirty = computed(() => Boolean(summary.value.trim() || opinion.value.trim() || withdrawalReason.value.trim()
  || materials.value.some((item) => item.value.trim() || item.label.trim())))
watch(dirty, (value) => emit('draftChange', value), { immediate: true })
let latestRead = 0
let selectedSubmissionId: string | undefined

function materialDraft(): MaterialDraft {
  return { key: crypto.randomUUID(), kind: 'TEXT', label: '', value: '' }
}

function memberName(id: string) {
  return props.members.find((member) => member.id === id)?.user.displayName ?? id
}

function showSubmission(next: Submission | undefined) {
  if (next?.id !== detail.value?.id) {
    opinion.value = ''
    withdrawalReason.value = ''
    preview.value = undefined
    materialsOpen.value = next?.status === 'PENDING' && props.task.allowedActions.includes('APPROVE')
  }
  detail.value = next
  if (focusSelectedRound && next) {
    focusSelectedRound = false
    void nextTick(() => {
      roundHeading.value?.focus({ preventScroll: true })
      roundHeading.value?.scrollIntoView({ block: 'nearest' })
    })
  }
  selectedSubmissionId = next?.id
}

function handleFailure(failure: unknown) {
  const details = failure instanceof ApiError ? failure.details?.violations : undefined
  violations.value = Array.isArray(details) ? details.filter((item): item is GateViolation =>
    typeof item === 'object' && item !== null
    && typeof item.reason === 'string' && Object.hasOwn(violationLabels, item.reason)
    && typeof item.objectId === 'string',
  ) : []
  if (failure instanceof ApiError && failure.status === 401) {
    emit('sessionExpired')
  } else {
    conflict.value = failure instanceof ApiError
      && (failure.code === 'SUBMISSION_STALE' || failure.code === 'VERSION_CONFLICT' || failure.code === 'STATE_CONFLICT')
    error.value = describeApiError(failure, '连接中断，可用相同内容重试原操作')
    if (failure instanceof ApiError && (failure.status === 403 || failure.status === 404)) emit('checkAccess')
  }
}

async function load(preferred?: string | null, explicit = false) {
  selectedSubmissionId = preferred ?? selectedSubmissionId
  const selectedId = selectedSubmissionId
  const read = ++latestRead
  loading.value = true
  try {
    const entries = await list<SubmissionSummary>(path)
    const next = entries.find((item) => item.id === selectedId) ?? (explicit ? undefined : entries[0])
    const selected = next ? await request<Submission>(`${path}/${next.id}`) : undefined
    if (read === latestRead) {
      history.value = entries
      showSubmission(selected)
      if (explicit && !selected) error.value = '无法访问此成果轮次'
    }
  } catch (failure) {
    if (read === latestRead) handleFailure(failure)
  } finally {
    if (read === latestRead) loading.value = false
  }
}

async function view(id: string) {
  if (busy.value) return
  error.value = ''
  if (id === detail.value?.id) return
  focusSelectedRound = true
  if (id !== props.preferredSubmissionId) emit('selectSubmission', id)
  else await load(id, true)
}

async function perform(write: () => Promise<SubmissionResult>, reset: () => void) {
  if (busy.value || conflict.value) return
  busy.value = true
  error.value = ''
  violations.value = []
  try {
    const result = await write()
    reset()
    emit('updated', result.task)
    emit('selectSubmission', result.submission.id)
    await load(result.submission.id)
  } catch (failure) {
    handleFailure(failure)
  } finally {
    busy.value = false
  }
}

function submit() {
  return perform(() => command(path, {
    expectedVersion: props.task.version,
    summary: summary.value.trim(),
    completeDirectly: true,
    materials: materials.value.map((item) => ({
      kind: item.kind,
      label: item.label.trim(),
      ...materialPayload(item),
    })),
  }), () => {
    summary.value = ''
    materials.value = [materialDraft()]
  })
}

function materialPayload(item: MaterialDraft) {
  switch (item.kind) {
    case 'TEXT': return { body: item.value.trim() }
    case 'LINK': return { url: item.value.trim() }
    case 'DOCUMENT': return { documentRevisionId: item.value }
  }
}

async function viewMaterial(material: SubmissionMaterial) {
  if (busy.value || !material.documentId || !material.documentRevisionId) return
  if (preview.value?.materialId === material.id) {
    preview.value = undefined
    return
  }
  busy.value = true
  error.value = ''
  const submission = detail.value?.id
  try {
    const revision = await request<Revision>(
      `${documentsPath(props.projectId)}/${material.documentId}/revisions/${material.documentRevisionId}`,
    )
    if (submission === detail.value?.id) preview.value = { materialId: material.id, revision }
  } catch (failure) {
    handleFailure(failure)
  } finally {
    busy.value = false
  }
}

function finish(action: 'approve' | 'return' | 'withdraw' | 'complete') {
  const current = detail.value
  if (!current || !active.value) return
  return perform(() => command(`${path}/${current.id}/${action}`, {
    expectedVersion: props.task.version,
    ...(action === 'withdraw' ? { reason: withdrawalReason.value.trim() }
      : action === 'complete' ? {} : { comment: opinion.value.trim() }),
  }), () => {
    opinion.value = ''
    withdrawalReason.value = ''
  })
}

function refresh() {
  if (busy.value) return
  error.value = ''
  emit('updated')
  void load(props.preferredSubmissionId ?? props.task.currentSubmissionId, Boolean(props.preferredSubmissionId))
}

defineExpose({ refresh, refreshing: computed(() => loading.value || busy.value) })

watch([() => props.task, () => props.preferredSubmissionId], ([task, preferred], [previous]) => {
  if (task !== previous) conflict.value = false
  const requested = preferred ?? (task.currentSubmissionId === previous?.currentSubmissionId ? undefined : task.currentSubmissionId)
  void load(requested, Boolean(preferred))
}, { immediate: true })
</script>

<template>
  <section class="submissions" :aria-busy="loading">
    <div v-if="error" class="feedback">
      <p role="alert">{{ error }}</p>
      <p v-if="conflict">刷新任务和成果后，再核对本轮材料与处理状态。</p>
      <button v-if="!violations.length" type="button" :disabled="busy" @click="refresh">刷新成果</button>
      <ul v-else class="gates">
        <li v-for="item in violations" :key="`${item.reason}-${item.objectId}`">
          <span>{{ violationLabels[item.reason] }}</span>
          <button v-if="item.reason === 'HARD_BLOCKER'" type="button" data-variant="quiet"
            @click="emit('openBlocker', item.objectId)">{{ item.title || `阻碍 ${item.objectId}` }}</button>
          <button v-else type="button" data-variant="quiet"
            @click="emit('openTask', item.objectId)">{{ item.title || `任务 ${item.objectId}` }}</button>
          <span v-if="item.status">{{ item.status === 'OPEN' ? '未解决' : taskStatusNames[item.status] || item.status }}</span>
        </li>
      </ul>
    </div>

    <form v-if="task.allowedActions.includes('SUBMIT')" class="form compose" @submit.prevent="submit">
      <h3>完成任务</h3>
      <p>提交后将保存成果并完成任务。</p>
      <label>成果说明 <textarea v-model="summary" rows="3" maxlength="60000" required></textarea></label>
      <fieldset v-for="(material, index) in materials" :key="material.key" class="form material-editor">
        <legend>材料 {{ index + 1 }}</legend>
        <label>类型
          <select v-model="material.kind" @change="material.value = ''">
            <option value="TEXT">成果正文</option>
            <option value="LINK">成果链接</option>
            <option value="DOCUMENT">固定文档版本</option>
          </select>
        </label>
        <label>名称 <input v-model="material.label" required maxlength="200"></label>
        <label v-if="material.kind === 'TEXT'">
          正文 <textarea v-model="material.value" rows="2" maxlength="60000" required></textarea>
        </label>
        <label v-else-if="material.kind === 'LINK'">链接 <input v-model="material.value" type="url" maxlength="2048" required></label>
        <DocumentRevisionPicker v-else v-model="material.value" :project-id="projectId" :disabled="busy"
          @check-access="emit('checkAccess')" @session-expired="emit('sessionExpired')" />
        <button v-if="materials.length > 1" type="button" data-variant="quiet" :disabled="busy"
          @click="materials.splice(index, 1)">移除材料</button>
      </fieldset>
      <div class="controls">
        <button type="button" data-variant="quiet" :disabled="busy || materials.length >= 20" @click="materials.push(materialDraft())">
          <Plus :size="16" aria-hidden="true" /> 添加材料
        </button>
        <button data-variant="primary"
          :disabled="busy || conflict || materials.some((item) => !item.value.trim())">
          完成任务
        </button>
      </div>
    </form>

    <div v-if="loading && !detail" role="status" class="skeleton">
      <span class="visually-hidden">正在读取成果…</span>
    </div>
    <p v-else-if="!history.length && !error" class="empty">暂无成果记录。</p>
    <article v-if="detail" class="round">
      <header class="round-heading">
        <h3 ref="roundHeading" tabindex="-1">第 {{ detail.submissionNo }} 轮成果</h3>
        <span class="result" :data-status="detail.status">{{ submissionStatusNames[detail.status] }}</span>
      </header>
      <p class="round-summary">{{ detail.summary }}</p>
      <p v-if="detail.status === 'COMPLETED' && detail.endedByMemberId" class="completion-actor">
        {{ memberName(detail.endedByMemberId) }}完成了任务
      </p>
      <div v-if="detail.decision || detail.endReason" class="decision" :data-status="detail.status">
        <MessageSquareText :size="18" aria-hidden="true" />
        <div v-if="detail.decision">
          <p class="decision-title">{{ memberName(detail.decision.reviewerMemberId) }}{{ detail.decision.decision === 'APPROVE' ? '确认通过' : '退回修改' }}</p>
          <p v-if="detail.decision.comment" class="text">{{ detail.decision.comment }}</p>
        </div>
        <div v-else>
          <p class="decision-title">
            {{ detail.endedByMemberId ? memberName(detail.endedByMemberId) : '' }}{{ detail.status === 'INVALIDATED' ? '取消了任务，本轮成果失效' : '撤回了本轮成果' }}
          </p>
          <p class="text">{{ detail.endReason }}</p>
        </div>
      </div>

      <div class="round-disclosures">
        <Disclosure v-if="detail.materials.length" v-model:open="materialsOpen" title="交付材料"
          :meta="`${detail.materials.length} 项`">
          <ul class="material-list">
            <li v-for="item in detail.materials" :key="item.id">
              <a v-if="item.kind === 'LINK' && item.url" :href="item.url" class="material-row" target="_blank" rel="noopener noreferrer">
                <Link2 :size="18" aria-hidden="true" />
                <span class="material-name">{{ item.label }}</span>
                <ArrowUpRight :size="16" class="material-action" aria-hidden="true" />
              </a>
              <template v-else-if="item.kind === 'DOCUMENT'">
                <button type="button" data-variant="quiet" class="material-row"
                  :disabled="busy || !item.documentId || !item.documentRevisionId"
                  :aria-label="item.revisionNo ? `${item.label} · v${item.revisionNo}` : item.label"
                  :aria-expanded="preview?.materialId === item.id" @click="viewMaterial(item)">
                  <FileText :size="18" aria-hidden="true" />
                  <span class="material-name">{{ item.label }}</span>
                  <span v-if="item.revisionNo" class="revision">v{{ item.revisionNo }}</span>
                  <span v-else-if="!item.documentRevisionId" class="revision">版本缺失</span>
                  <ChevronDown :size="16" class="material-action" aria-hidden="true" />
                </button>
                <div v-if="preview && preview.materialId === item.id" class="material-preview">
                  <strong>{{ preview.revision.title }}</strong>
                  <pre>{{ preview.revision.contentMarkdown }}</pre>
                </div>
              </template>
              <div v-else class="text-material">
                <div class="material-row"><FileText :size="18" aria-hidden="true" /><span class="material-name">{{ item.label }}</span></div>
                <p v-if="item.body" class="text">{{ item.body }}</p>
              </div>
            </li>
          </ul>
        </Disclosure>
        <Disclosure :key="detail.id" title="提交时的范围">
          <div class="scope-content">
            <dl class="round-members">
              <div><dt>提交人</dt><dd>{{ memberName(detail.submittedByMemberId) }}</dd></div>
              <div v-if="detail.reviewerSnapshotMemberId"><dt>提交时确认人</dt><dd>{{ memberName(detail.reviewerSnapshotMemberId) }}</dd></div>
            </dl>
            <h5>完成条件</h5>
            <ul v-if="detail.scopeSnapshot.acceptanceCriteria.length">
              <li v-for="entry in detail.scopeSnapshot.acceptanceCriteria" :key="entry.key">{{ entry.text }}</li>
            </ul>
            <p v-else>提交时无完成条件。</p>
            <h5>提交时的子任务</h5>
            <ul v-if="detail.scopeSnapshot.childTasks?.length"><li v-for="item in detail.scopeSnapshot.childTasks" :key="item.id">{{ item.title }} · {{ taskStatusNames[item.status] }}</li></ul>
            <p v-else>{{ detail.scopeSnapshot.childTasks ? '提交时无子任务。' : '这轮历史提交未记录子任务。' }}</p>
            <h5>提交时的前置任务</h5>
            <ul v-if="detail.scopeSnapshot.predecessors?.length"><li v-for="item in detail.scopeSnapshot.predecessors" :key="item.id">{{ item.title }} · {{ taskStatusNames[item.status] }}</li></ul>
            <p v-else>{{ detail.scopeSnapshot.predecessors ? '提交时无前置任务。' : '这轮历史提交未记录前置任务。' }}</p>
            <h5>文档依据</h5>
            <DocumentReferenceList v-if="detail.scopeSnapshot.documentReferences?.length"
              :references="detail.scopeSnapshot.documentReferences" :project-id="projectId"
              @check-access="emit('checkAccess')" @session-expired="emit('sessionExpired')" />
            <p v-else>{{ detail.scopeSnapshot.documentReferences ? '提交时无文档依据。' : '这轮历史提交未记录文档依据。' }}</p>
          </div>
        </Disclosure>
      </div>

      <div v-if="active && task.allowedActions.includes('COMPLETE')" class="form decision-form">
        <p>将保留原成果材料，并重新检查任务完成条件。</p>
        <button type="button" data-variant="primary" :disabled="busy || conflict" @click="finish('complete')">完成已有成果</button>
      </div>
      <div v-if="active && task.allowedActions.includes('APPROVE')" class="form decision-form">
        <label>确认意见 <textarea v-model="opinion" rows="2" maxlength="60000"></textarea></label>
        <div class="controls">
          <button type="button" :disabled="busy || conflict || !opinion.trim()" @click="finish('return')">退回修改</button>
          <button type="button" data-variant="primary" :disabled="busy || conflict" @click="finish('approve')">确认通过</button>
        </div>
      </div>
      <form v-if="active && task.allowedActions.includes('WITHDRAW')" class="form decision-form" @submit.prevent="finish('withdraw')">
        <label>撤回原因 <input v-model="withdrawalReason" maxlength="60000" required></label>
        <button :disabled="busy || conflict || !withdrawalReason.trim()">撤回本轮提交</button>
      </form>
    </article>

    <Disclosure v-if="history.length && (history.length > 1 || !detail)" title="成果历史" :meta="`${history.length} 轮`">
      <ol class="history">
        <li v-for="item in history" :key="item.id">
          <button type="button" data-variant="quiet" class="history-row" :aria-pressed="detail?.id === item.id"
            :aria-label="`第 ${item.submissionNo} 轮 · ${submissionStatusNames[item.status]}`" :disabled="busy"
            @click="view(item.id)">
            <span>第 {{ item.submissionNo }} 轮</span>
            <span class="result" :data-status="item.status">{{ submissionStatusNames[item.status] }}</span>
            <ChevronRight :size="16" class="history-arrow" aria-hidden="true" />
          </button>
        </li>
      </ol>
    </Disclosure>
  </section>
</template>

<style scoped>
.submissions { display: grid; gap: var(--space-5); }
h3, h5, p { margin: 0; }
h3 { font-size: 1.125rem; font-weight: 650; }
h5 { font-size: .875rem; font-weight: 650; }
.round { min-width: 0; }
.round-heading, .round-members, .controls, .gates li {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2);
}
.round-heading { gap: var(--space-3); }
.round-summary { margin-block: var(--space-3) var(--space-2); max-width: 70ch; font-size: 1rem; line-height: 1.6; }
.completion-actor { color: var(--color-text-muted); font-size: .8125rem; }
.round-members { margin: 0; gap: var(--space-1) var(--space-4); font-size: .8125rem; }
.round-members div { display: flex; flex-wrap: wrap; gap: 0 var(--space-1); }
.round-members dt { color: var(--color-text-muted); }
.round-members dd { margin: 0; }
.result {
  display: inline-block;
  width: max-content;
  padding: .125rem var(--space-2);
  border-radius: 999px;
  background: var(--color-nav);
  color: var(--color-text-muted);
  font-size: .75rem;
  font-weight: 650;
  white-space: nowrap;
}
.result[data-status="APPROVED"], .result[data-status="COMPLETED"] { color: var(--color-done); background: var(--color-done-bg); }
.result[data-status="PENDING"], .result[data-status="RETURNED"] { color: var(--color-review); background: var(--color-review-bg); }
.decision {
  display: flex;
  align-items: flex-start;
  gap: var(--space-3);
  margin-top: var(--space-4);
  padding: var(--space-3);
  border-radius: var(--radius-control);
  background: var(--color-canvas);
}
.decision[data-status="RETURNED"] { background: var(--color-review-bg); }
.decision[data-status="APPROVED"] { background: var(--color-done-bg); }
.decision > :deep(svg) { flex: none; margin-top: 2px; color: var(--color-text-muted); }
.decision[data-status="RETURNED"] > :deep(svg) { color: var(--color-review); }
.decision[data-status="APPROVED"] > :deep(svg) { color: var(--color-done); }
.decision-title { font-weight: 650; }
.decision .text { margin-top: var(--space-1); }

.round-disclosures { margin-top: var(--space-4); border-top: 1px solid var(--color-divider); }
.material-list, .history, .gates { margin: 0; padding: 0; list-style: none; }
.material-list { border: 1px solid var(--color-divider); border-radius: var(--radius-control); }
.material-list li + li { border-top: 1px solid var(--color-divider); }
.material-row {
  display: flex;
  align-items: center;
  justify-content: flex-start;
  gap: var(--space-2);
  width: 100%;
  min-height: 2.75rem;
  color: var(--color-text);
  padding: var(--space-2) var(--space-3);
  text-align: start;
  text-decoration: none;
}
:is(a, button).material-row:hover { background: var(--color-canvas); color: var(--color-accent); }
.material-row :deep(svg) { flex: none; color: var(--color-accent); }
.material-row :deep(.material-action) { color: var(--color-text-muted); margin-inline-start: auto; }
.material-row[aria-expanded="true"] :deep(.material-action) { transform: rotate(180deg); }
.material-name { min-width: 0; overflow-wrap: anywhere; font-weight: 600; }
.revision { color: var(--color-accent); font-size: .75rem; padding-inline: var(--space-1); background: var(--color-nav); font-variant-numeric: tabular-nums; }
.material-preview, .text-material p { padding: var(--space-2) var(--space-3) var(--space-3); }
.material-preview pre { margin-block: var(--space-2) 0; }
.scope-content { display: grid; gap: var(--space-2); }
.scope-content > ul { margin: 0; padding-inline-start: var(--space-5); }

.history li + li { border-top: 1px solid var(--color-divider); }
.history-row {
  justify-content: flex-start;
  width: 100%;
  gap: var(--space-3);
  min-height: 2.75rem;
  padding-inline: var(--space-3);
  text-align: start;
}
.history-row[aria-pressed="true"] { color: var(--color-accent); background: var(--color-selected); font-weight: 650; }
.history-arrow { margin-inline-start: auto; flex: none; color: var(--color-text-muted); }
.form, label { min-width: 0; display: grid; gap: var(--space-2); }
.form { max-width: 44rem; gap: var(--space-3); }
.form > button { justify-self: start; }
label, legend { font-weight: 600; }
label :is(input, textarea, select) { font-weight: 400; }
.form .controls { justify-content: flex-end; }
.compose { padding-bottom: var(--space-4); border-bottom: 1px solid var(--color-divider); }
.material-editor { margin: 0; padding: var(--space-3); border: 1px solid var(--color-divider); border-radius: var(--radius-control); }
.material-editor legend { padding-inline: var(--space-1); }
.decision-form { margin-top: var(--space-4); }
.round-heading h3:focus-visible { outline-offset: 4px; }
.text, .round-summary, pre { white-space: pre-wrap; overflow-wrap: anywhere; }
pre { padding: var(--space-3); background: var(--color-canvas); border-radius: var(--radius-control); }
.empty { color: var(--color-text-muted); }
.feedback { display: grid; gap: var(--space-2); padding: var(--space-3); background: var(--color-error-bg); border-radius: var(--radius-control); }
.feedback > button { justify-self: start; }
.gates li { color: var(--color-text-muted); }
.gates button { color: var(--color-accent); padding-inline: var(--space-1); }
</style>
