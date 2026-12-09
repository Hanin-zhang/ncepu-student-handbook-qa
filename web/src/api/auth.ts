import { request } from './client'
import type { LoginResp } from './types'

export interface EmailLoginResp extends LoginResp {
  newUser: boolean
}

/** R-01 密码登录。失败为 401/1002（不是 1001）。 */
export const loginWithPassword = (username: string, password: string) =>
  request<LoginResp>('/api/auth/login', { method: 'POST', body: { username, password } })

/** R-22 发送邮箱验证码。限流时 429/1005，data.retryAfterSeconds 可直接做倒计时。 */
export const sendEmailCode = (email: string) =>
  request<null>('/api/auth/email/code', { method: 'POST', body: { email } })

/**
 * R-23 邮箱验证码登录/注册：一次调用完成“校验验证码 + 建号/登录”。
 * 已存在的邮箱会忽略 username/password（后端语义）。
 */
export const loginWithEmail = (payload: {
  email: string
  code: string
  username?: string
  password?: string
  displayName?: string
}) => request<EmailLoginResp>('/api/auth/email/login', { method: 'POST', body: payload })
