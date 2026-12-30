import { request } from './client'

export interface PolicyPreview {
  token: string
  url: string
  title: string
  version: string
  publisher: string
  publishedAt: string | null
  fetchedAt: string
  parser: string
  body: string
  duplicateTitle: string | null
  unchanged: boolean
  replacing: boolean
  revision: number
}

export interface Confirmation {
  token: string
  title: string
  version: string
  publisher: string
  replace: boolean
  allowDuplicate: boolean
}

// 只接受 HTTP(S) 链接。服务端在连接时校验实际解析到的公网地址及每一次跳转。
export function isWebPage(value: string) {
  const authority = /^https?:\/\/([^/?#]+)/i.exec(value)?.[1]
  if (!authority || /[@%]/.test(authority) || /[\s\\]/.test(value)) return false
  try {
    const url = new URL(value)
    const host = url.hostname.replace(/\.$/, '')
    if (url.username || url.password || url.port) return false
    if (host.startsWith('[')) return /^\[[23][0-9a-f]{3}:/.test(host)
    if (!host.includes('.') || /\.(localhost|internal|local|home\.arpa)$/.test(host)) return false
    if (/^[0-9.]+$/.test(host)) {
      const [a, b] = host.split('.').map(Number)
      return a > 0 && a < 224 && a !== 127 && a !== 10 && !(a === 169 && b === 254) &&
        !(a === 172 && b >= 16 && b <= 31) && !(a === 192 && b === 168) && !(a === 100 && b >= 64 && b <= 127)
    }
    return true
  } catch {
    return false
  }
}

export async function webSource(docId: string) {
  const data = await request<{ url: string }>(`/api/documents/${encodeURIComponent(docId)}/web-source`)
  if (!isWebPage(data?.url)) throw new Error('网页来源不可用')
  return data.url
}

export async function previewPolicy(url: string) {
  const data = await request<PolicyPreview>('/api/admin/documents/web/preview', {
    method: 'POST', body: { url }
  })
  if (!data?.token || !data.body || !isWebPage(data.url)) throw new Error('无法预览此网页')
  return data
}

export async function confirmPolicy(body: Confirmation) {
  const result = await request<{ status: string; docId: string; chunkCount: number; message: string }>(
    '/api/admin/documents/web/confirm', { method: 'POST', body }
  )
  if (result?.status !== 'SUCCESS' || !result.docId) throw new Error('入库状态未确认')
  return result
}
