export interface TaskComment {
  id: string
  taskId: string
  parentCommentId: string | null
  authorMemberId: string
  revisionId: string
  contentMarkdown: string
  version: number
  createdAt: string
  updatedAt: string
}

export interface CommentRevisionSummary {
  id: string
  commentId: string
  revisionNo: number
  editorMemberId: string
  createdAt: string
}

export interface CommentRevision extends CommentRevisionSummary {
  contentMarkdown: string
}

export interface CommentPage<T> {
  items: T[]
  page: number
  pageSize: number
  total: number
}
