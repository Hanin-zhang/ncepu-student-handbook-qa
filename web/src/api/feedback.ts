import { request } from './client'
import type { Citation, PageResult } from './types'

export const reasons = {
  INCORRECT: '回答错误', CITATION: '引用错误', INCOMPLETE: '回答不完整',
  UNRESOLVED: '未解决问题', OTHER: '其他'
}
export type Reason = keyof typeof reasons
export type Rating = 'HELPFUL' | 'UNHELPFUL'
interface Evaluation {
  rating: Rating
  reason: Reason | null
  note: string | null
  version: number
}
export interface FeedbackState extends Evaluation {
  messageId: string
  handled: boolean
}
export interface FeedbackItem extends Evaluation {
  messageId: string
  username: string | null
  question: string | null
  updatedAt: string
  handledAt: string | null
  handler: string | null
  handlingNote: string | null
}
export interface FeedbackDetail {
  item: FeedbackItem
  answer: string
  modelId: string | null
  citations: Citation[]
}

export const submitFeedback = (id: string, body: Evaluation) =>
  request<FeedbackState>(`/api/messages/${id}/feedback`, { method: 'PUT', body })

export const feedbackPage = (query: { page: number; size: number; rating?: Rating; reason?: Reason; handled?: boolean }) =>
  request<PageResult<FeedbackItem>>('/api/admin/feedback', { query })

export const feedbackDetail = (id: string) => request<FeedbackDetail>(`/api/admin/feedback/${id}`)

export const handleFeedback = (item: FeedbackItem, note: string) =>
  request<void>(`/api/admin/feedback/${item.messageId}/handle`, {
    method: 'PATCH', body: { version: item.version, note }
  })
