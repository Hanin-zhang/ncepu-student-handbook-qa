import { request, requestVoid } from './client'
import type { DailyQuota, MessageItem, PageResult, SessionItem, SessionMemoryResp, SessionModelResp, SessionTitleResp } from './types'

export const getDailyQuota = () => request<DailyQuota>('/api/chat/quota')

export const listSessions = (page = 1, size = 50) =>
  request<PageResult<SessionItem>>('/api/sessions', { query: { page, size } })

export interface SessionWindow {
  pinnedItems: SessionItem[]
  items: SessionItem[]
  nextCursor: string | null
  hasMore: boolean
}

export const fetchWindow = (cursor?: string, size?: number) =>
  request<SessionWindow>('/api/sessions/window', { query: { cursor, size } })

export const sessionSummary = (id: string) => request<SessionItem>(`/api/sessions/${id}`)

export const pinSession = (id: string, pinned: boolean) =>
  request<SessionItem>(`/api/sessions/${id}/pin`, { method: 'PATCH', body: { pinned } })

export const createSession = (title?: string | null, modelId?: string | null, memoryEnabled = false) =>
  request<SessionMemoryResp & {session: SessionItem}>('/api/sessions', {
    method: 'POST',
    body: { title: title ?? null, modelId: modelId ?? null, memoryEnabled }
  })

export const getSessionMemory = (sessionId: string) =>
  request<SessionMemoryResp>(`/api/sessions/${sessionId}/memory`)

export const updateSessionMemory = (sessionId: string, memoryEnabled: boolean) =>
  request<SessionMemoryResp>(`/api/sessions/${sessionId}/memory`, {
    method: 'PATCH',
    body: { memoryEnabled }
  })

/** 切换当前会话模型：只更新该会话的 model_id，不新建会话。 */
export const updateSessionModel = (sessionId: string, modelId: string) =>
  request<SessionModelResp>(`/api/sessions/${sessionId}/model`, {
    method: 'PATCH',
    body: { modelId }
  })

/** R-26：手动改标题（改后 title_source=USER，自动生成不再覆盖）。 */
export const renameSession = (sessionId: string, title: string) =>
  request<SessionTitleResp>(`/api/sessions/${sessionId}`, { method: 'PATCH', body: { title } })

export const deleteSession = (sessionId: string) =>
  requestVoid(`/api/sessions/${sessionId}`, { method: 'DELETE' })

export const listMessages = (sessionId: string, page = 1, size = 50) =>
  request<PageResult<MessageItem>>(`/api/sessions/${sessionId}/messages`, { query: { page, size } })
