import { ApiResponse, ErrorCode } from './types'

const TOKEN_KEY = 'campus_rag_token'

/** 「记住我」勾选 → localStorage（跨会话）；不勾选 → sessionStorage（关标签即失效）。 */
export function getToken(): string | null {
  return localStorage.getItem(TOKEN_KEY) ?? sessionStorage.getItem(TOKEN_KEY)
}

export function setToken(token: string | null, remember = true): void {
  localStorage.removeItem(TOKEN_KEY)
  sessionStorage.removeItem(TOKEN_KEY)
  if (!token) return
  ;(remember ? localStorage : sessionStorage).setItem(TOKEN_KEY, token)
}

/** 统一的业务异常：页面只需 catch 它并展示 message。 */
export class ApiError extends Error {
  readonly code: number
  readonly status: number
  readonly traceId: string
  readonly retryAfterSeconds?: number

  constructor(code: number, status: number, message: string, traceId: string, retryAfter?: number) {
    super(message)
    this.name = 'ApiError'
    this.code = code
    this.status = status
    this.traceId = traceId
    this.retryAfterSeconds = retryAfter
  }
}

type UnauthorizedHandler = (message: string) => void
let onUnauthorized: UnauthorizedHandler = () => {}
export function setUnauthorizedHandler(fn: UnauthorizedHandler): void {
  onUnauthorized = fn
}

// 迟到的旧凭证响应不能注销刚刚登录的新账号。
export function unauthorized(token: string | null, message: string) {
  if (token && token === getToken()) onUnauthorized(message)
}

export function newTraceId(): string {
  const rand = Math.random().toString(36).slice(2, 10)
  return `web-${Date.now().toString(36)}-${rand}`
}

export interface RequestOptions {
  method?: string
  query?: Record<string, string | number | boolean | undefined | null>
  body?: unknown
  headers?: Record<string, string>
  /** 上传等场景需要自己组装 FormData */
  formData?: FormData
}

function buildUrl(path: string, query?: RequestOptions['query']): string {
  const url = path.startsWith('http') ? path : path
  if (!query) return url
  const params = new URLSearchParams()
  for (const [k, v] of Object.entries(query)) {
    if (v !== undefined && v !== null && v !== '') params.append(k, String(v))
  }
  const qs = params.toString()
  return qs ? `${url}?${qs}` : url
}

export function authHeaders(extra?: Record<string, string>): Record<string, string> {
  const headers: Record<string, string> = { 'X-Trace-Id': newTraceId(), ...extra }
  const token = getToken()
  if (token) headers.Authorization = `Bearer ${token}`
  return headers
}

/**
 * 统一请求：
 * - 解析 `{code,data,message,traceId}`；非 0 抛 ApiError
 * - 已登录凭证失效时清理状态，登录接口保留自身的错误提示
 * - 413 可能来自网关或应用，不能据此判断单个文件的大小
 */
export async function request<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const { method = 'GET', query, body, headers, formData } = options
  const token = getToken()
  const init: RequestInit = {
    method,
    headers: authHeaders({
      ...(formData ? {} : { 'Content-Type': 'application/json' }),
      ...headers
    })
  }
  if (formData) init.body = formData
  else if (body !== undefined) init.body = JSON.stringify(body)

  const resp = await fetch(buildUrl(path, query), init)

  let payload: ApiResponse<T> | null = null
  try {
    payload = (await resp.json()) as ApiResponse<T>
  } catch {
    // 网关可能返回 HTML，统一在下方按 HTTP 状态处理。
  }

  if (resp.status === 413) {
    throw new ApiError(
      payload?.code ?? 0, 413,
      payload?.message || '请求体超过服务器大小限制（HTTP 413），请联系管理员检查上传配置。',
      payload?.traceId || ''
    )
  }

  if (payload && payload.code !== ErrorCode.OK) {
    const retryAfter = resp.headers.get('Retry-After')
    if (payload.code === ErrorCode.UNAUTHORIZED && !path.endsWith('/login')) unauthorized(token, payload.message)
    throw new ApiError(
      payload.code,
      resp.status,
      payload.message || '请求失败',
      payload.traceId,
      retryAfter ? Number(retryAfter) : undefined
    )
  }

  if (!resp.ok) throw new ApiError(0, resp.status, `请求失败（HTTP ${resp.status}）`, '')
  return payload ? payload.data : (undefined as T)
}

/** 204 等无响应体的请求。 */
export async function requestVoid(path: string, options: RequestOptions = {}): Promise<void> {
  const token = getToken()
  const resp = await fetch(buildUrl(path, options.query), {
    method: options.method ?? 'GET',
    headers: authHeaders({ 'Content-Type': 'application/json', ...options.headers })
  })
  if (resp.status === 204) return
  let payload: ApiResponse<unknown> | null = null
  try {
    payload = (await resp.json()) as ApiResponse<unknown>
  } catch {
    /* 无 body */
  }
  if (payload && payload.code !== ErrorCode.OK) {
    if (payload.code === ErrorCode.UNAUTHORIZED) unauthorized(token, payload.message)
    throw new ApiError(payload.code, resp.status, payload.message, payload.traceId)
  }
  if (!resp.ok) throw new ApiError(0, resp.status, `请求失败（HTTP ${resp.status}）`, '')
}
