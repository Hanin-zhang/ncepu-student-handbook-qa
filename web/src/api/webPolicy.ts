import { request } from './client'

export interface PolicyPreview {
  token: string
  url: string
  title: string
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
  publisher: string
  replace: boolean
  allowDuplicate: boolean
}

// 服务端按配置精确校验站点。显示链接时再检查协议和学校域名，绝不直接跳转到引用中的 source。
export function isSchoolPage(value: string) {
  if (!/^https:\/\//i.test(value) || /[\s\\]/.test(value)) return false
  try {
    const url = new URL(value)
    return !url.username && !url.password && !url.port &&
      (url.hostname === 'ncepu.edu.cn' || url.hostname.endsWith('.ncepu.edu.cn'))
  } catch {
    return false
  }
}

export async function webSource(docId: string) {
  const data = await request<{ url: string }>(`/api/documents/${encodeURIComponent(docId)}/web-source`)
  if (!isSchoolPage(data?.url)) throw new Error('官网来源不可用')
  return data.url
}

export async function previewPolicy(url: string) {
  const data = await request<PolicyPreview>('/api/admin/documents/web/preview', {
    method: 'POST', body: { url }
  })
  if (!data?.token || !data.body || !isSchoolPage(data.url)) throw new Error('无法预览此网页')
  return data
}

export async function confirmPolicy(body: Confirmation) {
  const result = await request<{ status: string; docId: string; chunkCount: number; message: string }>(
    '/api/admin/documents/web/confirm', { method: 'POST', body }
  )
  if (result?.status !== 'SUCCESS' || !result.docId) throw new Error('入库状态未确认')
  return result
}
