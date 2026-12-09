import { request, requestVoid } from './client'
import type { MessageItem, PageResult, SessionItem, SessionTitleResp } from './types'

export const listSessions = (page = 1, size = 50) =>
  request<PageResult<SessionItem>>('/api/sessions', { query: { page, size } })

export const createSession = (title?: string, modelId?: string | null) =>
  request<{ sessionId: string }>('/api/sessions', {
    method: 'POST',
    body: { title: title ?? null, modelId: modelId ?? null }
  })

/** R-26：手动改标题（改后 title_source=USER，自动生成不再覆盖）。 */
export const renameSession = (sessionId: string, title: string) =>
  request<SessionTitleResp>(`/api/sessions/${sessionId}`, { method: 'PATCH', body: { title } })

export const deleteSession = (sessionId: string) =>
  requestVoid(`/api/sessions/${sessionId}`, { method: 'DELETE' })

export const listMessages = (sessionId: string, page = 1, size = 50) =>
  request<PageResult<MessageItem>>(`/api/sessions/${sessionId}/messages`, { query: { page, size } })
