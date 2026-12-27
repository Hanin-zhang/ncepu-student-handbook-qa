/** 后端统一响应体（02 §4.1 / P11 §1）。 */
export interface ApiResponse<T> {
  code: number
  data: T
  message: string
  traceId: string
}

/** 分页结果（P07 起统一形状）。 */
export interface PageResult<T> {
  items: T[]
  total: number
  page: number
  size: number
}

/** 业务码 → HTTP 的对应关系见 docs/api/admin.md §1.2。 */
export const ErrorCode = {
  OK: 0,
  PARAM_INVALID: 1001,
  UNAUTHORIZED: 1002,
  FORBIDDEN: 1003,
  NOT_FOUND: 1004,
  RATE_LIMITED: 1005,
  STATE_CONFLICT: 1006,
  DUPLICATE: 1007,
  QUESTION_TOO_LONG: 4001,
  DAILY_QUOTA_EXHAUSTED: 4002,
  DOC_UNSUPPORTED: 2001,
  DOC_INGEST_FAILED: 2002,
  DOC_DELETE_FAILED: 2003
} as const

export interface LoginResp {
  token: string
  expiresIn: number
  roles: string[]
  displayName: string
}

export interface CurrentUser {
  userId: number
  username: string
  displayName: string
  icon: string | null
  iconUrl: string | null
  roles: string[]
}

export interface ModelItem {
  id: string
  displayName: string
  provider: string | null
}

export interface ModelList {
  defaultModel: string | null
  models: ModelItem[]
}

export interface DailyQuota {
  enabled: boolean
  dailyLimit: number
  usedCount: number
  remainingCount: number
  resetAt: string | null
}

export interface SessionItem {
  sessionId: string
  title: string
  modelId: string | null
  updatedAt: string
  messageCount?: number
  pinnedAt?: string | null
  titleSource: 'AUTO' | 'USER' | null
  memoryEnabled: boolean
}

export interface SessionMemoryResp {
  sessionId: string
  memoryEnabled: boolean
}

export interface SessionModelResp {
  sessionId: string
  modelId: string
}

export interface SessionTitleResp {
  sessionId: string
  title: string
  titleSource: 'AUTO' | 'USER'
}

export interface Citation {
  docId: string
  title: string
  sectionPath: string
  clause: string
  source: string
  version: string
  chunkIndex: number
  score: number | null
  snippet: string
  rank: number
}

export interface MessageItem {
  feedback?: import('./feedback').FeedbackState | null
  messageId: string
  role: 'USER' | 'ASSISTANT'
  content: string
  status: 'PENDING' | 'REVIEWING' | 'OK' | 'REFUSED' | 'ERROR'
  refusalReason: string | null
  modelId: string | null
  latencyMs: number | null
  createdAt: string
  citations: Citation[]
}

export interface DocumentItem {
  docId: string
  webActive?: boolean | null
  fileName: string
  title: string
  version: string
  status: string
  sizeBytes: number
  chunkCount: number
  errorMessage: string | null
  createdAt: string
  updatedAt: string
}

export interface DocumentDeleteResult {
  documentId: string
  status: 'DELETED'
  affectedChunks: number
}

export interface DocumentChunk {
  chunkIndex: number
  sectionPath: string
  clause: string | null
  tokenCount: number | null
  qdrantPointId: string
}

export interface DocumentDetail extends DocumentItem {
  source: string
  permission: string
  mimeType: string
  sha256: string
  uploaderId: number
  chunks: DocumentChunk[]
}

export interface BannedWord {
  id: number
  word: string
  scope: 'QUESTION' | 'ANSWER' | 'BOTH'
  matchType: string
  enabled: boolean
  createdBy: number | null
  createdAt: string
  updatedAt: string
}

export interface ChatLogItem {
  logId: string
  userId: number
  username: string | null
  sessionId: string
  question: string | null
  status: string
  refused: boolean
  latencyMs: number | null
  traceId: string
  createdAt: string
}

export interface AuditLogItem {
  id: string
  action: string
  result: string
  operatorId: number | null
  resourceType: string | null
  resourceId: string | null
  detail: Record<string, unknown> | string | null
  ip: string | null
  userAgent: string | null
  traceId: string | null
  createdAt: string
}

export interface ComponentHealth {
  name: string
  healthy: boolean
  version: string | null
  latencyMs: number | null
  error: string | null
}

export interface DependencyHealth {
  name: string
  healthy: boolean
  detail: string | null
  latencyMs: number | null
}

export interface AggregateHealth {
  status: 'UP' | 'DEGRADED'
  java: ComponentHealth
  python: ComponentHealth
  dependencies: DependencyHealth[]
}

export interface SelfHealth {
  status: string
  version: string
}
