import type { TaskScope } from './tasks'
import type { ApiError } from '@/shared/api/http'

export type GenerationStatus = 'PENDING' | 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'CANCELLED' | 'TIMED_OUT' | 'OUTCOME_UNKNOWN'

export const generationStatuses: Record<GenerationStatus, string> = {
  PENDING: '等待生成',
  RUNNING: '正在生成',
  SUCCEEDED: '草案已生成',
  FAILED: '生成失败',
  CANCELLED: '已取消',
  TIMED_OUT: '生成超时',
  OUTCOME_UNKNOWN: '结果未知',
}

export interface Generation {
  generationId: string
  attemptId: string
  status: GenerationStatus
  draftId: string | null
  version: number
  error: { code: string; message: string } | null
}

export interface SourceSelection {
  type: 'DOCUMENT' | 'COMMENT' | 'ACTIVITY'
  objectId: string
  version: string
}

export interface DraftSource extends Omit<SourceSelection, 'type'> {
  type: SourceSelection['type'] | 'TASK'
  ref: string
  headVersion: string
  title: string
  excerpt: string
}

export interface DraftContent extends TaskScope {
  assumptions: { text: string; sourceRefs: string[] }[]
}

interface DraftItemBase {
  itemKey: string
  parentItemKey: string | null
  status: 'AVAILABLE' | 'ADOPTED'
  sourceRefs: string[]
  humanModified: boolean
}

export interface AdoptionMapping { itemKey: string; taskId: string }

interface DraftBase {
  id: string
  generationId: string
  attemptId: string
  status: 'OPEN' | 'PARTIALLY_ADOPTED' | 'ADOPTED' | 'DISCARDED'
  version: number
  sources: DraftSource[]
  questions: { text: string; sourceRefs: string[] }[]
  warnings: { code: string; message: string; sourceRefs: string[] }[]
}

export interface TaskDraft extends DraftBase {
  kind: 'TASK_BREAKDOWN'
  items: (DraftItemBase & { kind: 'TASK'; content: DraftContent })[]
  mappings: AdoptionMapping[]
}

export const handoverSections = {
  GOAL: '目标',
  DECISIONS: '决定',
  PROGRESS: '进展',
  BLOCKERS: '阻碍',
  QUESTIONS: '待确认问题',
}

export const handoverBases = { RECORD: '正式记录', STATEMENT: '成员陈述', INFERENCE: '推断' }

export interface HandoverPoint {
  text: string
  basis: keyof typeof handoverBases
  sourceRefs: string[]
}

export interface HandoverNote {
  title: string
  sections: { type: keyof typeof handoverSections; points: HandoverPoint[] }[]
}

export interface PublishedNote {
  documentId: string
  documentRevisionId: string
}

export interface HandoverDraft extends DraftBase {
  kind: 'HANDOVER'
  targetTaskId: string
  items: (DraftItemBase & { kind: 'NOTE'; content: HandoverNote })[]
  publishedNote: PublishedNote | null
}

export interface CapturedSource {
  ref: string
  type: DraftSource['type']
  objectId: string
  version: string
  title: string
  content: string
}

export type PublishedHandoverSource = Pick<CapturedSource, 'ref' | 'type' | 'version' | 'title'>

export const handoverActivityNames: Record<string, string> = {
  TASK_CREATED: '创建任务',
  TASK_READY: '整理就绪',
  TASK_STARTED: '开始执行',
  TASK_CANCELLED: '取消任务',
  TASK_RESTORED: '恢复任务',
  TASK_REOPENED: '重新打开任务',
}

export function handoverSourceTitle(source: Pick<CapturedSource, 'type' | 'title' | 'ref'>) {
  return (source.type === 'ACTIVITY' ? handoverActivityNames[source.title] : source.title)
    || source.title || source.ref
}

export function handoverSourceBody(source: CapturedSource) {
  if (source.type === 'DOCUMENT' || source.type === 'COMMENT') return source.content
  try {
    const data = JSON.parse(source.content)
    if (source.type === 'ACTIVITY') {
      return `${handoverSourceTitle(source)} · ${new Date(data.occurredAt).toLocaleString()}`
    }
    return JSON.stringify(data, null, 2)
  } catch {
    return source.content
  }
}

export interface HandoverActivity {
  id: string
  eventType: string
  createdAt: string
}

export type AiDraft = TaskDraft | HandoverDraft

export function draftErrorMessage(error: ApiError, sources: DraftSource[]) {
  const changes = error.details?.sources
  if (error.code !== 'SOURCE_CHANGED' || !Array.isArray(changes)) return error.message
  const titles = sources.filter(source => changes.some(item => item?.ref === source.ref))
    .map(source => `《${source.title}》`)
  return [error.message, ...titles].join(' ')
}
