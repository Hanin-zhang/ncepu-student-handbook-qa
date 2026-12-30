import { request } from './client'
import type { Citation, PageResult } from './types'

export type ReviewStatus = 'WAITING' | 'APPROVED' | 'REJECTED'
export interface ReviewItem {
  messageId: string
  question: string
  modelId?: string
  status: ReviewStatus
  version: number
  createdAt: string
  reviewedAt?: string
  reviewer?: string
  reason?: string
}
export interface ReviewQueue {
  mode: 0 | 1
  configWarning: boolean
  stats: { waiting: number; approved: number; rejected: number; averageSeconds?: number | null }
  tasks: PageResult<ReviewItem>
}
export interface ReviewDetail { item: ReviewItem; answer: string; citations: Citation[] }

export const reviewPage = (status: ReviewStatus, page: number, size: number) =>
  request<ReviewQueue>('/api/reviews', { query: { status, page, size } })

export const reviewDetail = (id: string) => request<ReviewDetail>(`/api/reviews/${id}`)

export const decideReview = (item: ReviewItem, approve: boolean, reason: string) =>
  request<void>(`/api/reviews/${item.messageId}/decision`, {
    method: 'POST', body: { version: item.version, approve, reason }
  })
