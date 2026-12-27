import { type ApiResponse, type Citation, type DailyQuota, ErrorCode } from './types'
import { ApiError, authHeaders, getToken, unauthorized } from './client'

/** SSE 七帧（docs/api/chat-sse.md §3）。 */
export type SseEvent =
  | { event: 'started'; data: { messageId: string; traceId: string; sessionId: string; quota?: DailyQuota } }
  | { event: 'content'; data: { delta: string; seq: number } }
  | { event: 'citation'; data: { citations: Citation[] } }
  | { event: 'review_pending'; data: { messageId: string } }
  | { event: 'refusal'; data: { reason: string; message: string } }
  | { event: 'error'; data: { code: string; message: string } }
  | { event: 'done'; data: { messageId: string; answerLen: number; citationCount: number } }
  | { event: 'ping'; data: { t: number } }

export interface StreamHandlers {
  onEvent: (e: SseEvent) => void
  /** 流建立前的失败（HTTP 4xx/5xx + JSON），不是 SSE error 帧 */
  onPrepareError?: (err: ApiError, quota?: DailyQuota) => void
}

function parseFrame(raw: string): SseEvent | null {
  let eventName = 'message'
  const dataLines: string[] = []
  for (const line of raw.split('\n')) {
    if (line.startsWith('event:')) eventName = line.slice(6).trim()
    else if (line.startsWith('data:')) dataLines.push(line.slice(5).trim())
  }
  if (dataLines.length === 0) return null
  try {
    return { event: eventName, data: JSON.parse(dataLines.join('\n')) } as SseEvent
  } catch {
    return null
  }
}

/**
 * 提问（R-08）。必须用 fetch + ReadableStream，EventSource 带不了 Authorization。
 * - prepare 失败 → onPrepareError（页面显示为气泡/提示）
 * - 进入流后一切失败都走 error 帧，done 一定是末帧
 */
export async function streamChat(
  sessionId: string,
  question: string,
  traceId: string,
  signal: AbortSignal,
  handlers: StreamHandlers
): Promise<void> {
  const token = getToken()
  const resp = await fetch('/api/chat', {
    method: 'POST',
    headers: authHeaders({ 'Content-Type': 'application/json', Accept: 'text/event-stream', 'X-Trace-Id': traceId }),
    body: JSON.stringify({ sessionId, question }),
    signal
  })

  if (!resp.ok || !resp.body) {
    let payload: ApiResponse<unknown> | null = null
    try {
      payload = (await resp.json()) as ApiResponse<unknown>
    } catch {
      /* 无 body */
    }
    const err = new ApiError(
      payload?.code ?? 0,
      resp.status,
      payload?.message ?? `请求失败（HTTP ${resp.status}）`,
      payload?.traceId ?? ''
    )
    if (payload?.code === ErrorCode.UNAUTHORIZED) {
      unauthorized(token, payload.message)
      throw err
    }
    handlers.onPrepareError?.(err, payload?.code === ErrorCode.DAILY_QUOTA_EXHAUSTED
      ? payload.data as DailyQuota : undefined)
    return
  }

  const reader = resp.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''

  while (true) {
    const { value, done } = await reader.read()
    if (done) break
    buffer += decoder.decode(value, { stream: true })
    let idx = buffer.indexOf('\n\n')
    while (idx !== -1) {
      const raw = buffer.slice(0, idx)
      buffer = buffer.slice(idx + 2)
      const frame = parseFrame(raw)
      if (frame) handlers.onEvent(frame)
      idx = buffer.indexOf('\n\n')
    }
  }
  if (buffer.trim()) {
    const frame = parseFrame(buffer)
    if (frame) handlers.onEvent(frame)
  }
}
