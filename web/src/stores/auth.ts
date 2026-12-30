import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import { getToken, setToken, request } from '@/api/client'
import { loginWithEmail as loginWithEmailApi, loginWithPassword as loginWithPasswordApi } from '@/api/auth'
import type { CurrentUser } from '@/api/types'

/** 登录页未实现（本次范围外），这里只负责持有 token 与当前用户。 */
export const useAuthStore = defineStore('auth', () => {
  const token = ref<string | null>(getToken())
  const user = ref<CurrentUser | null>(null)
  const loaded = ref(false)

  const isAuthed = computed(() => !!token.value)
  const isAdmin = computed(() => (user.value?.roles ?? []).includes('ADMIN'))

  const canReview = computed(() => isAdmin.value || !!user.value?.roles.includes('REVIEWER'))

  async function fetchMe(force = false): Promise<void> {
    if (loaded.value && !force) return
    user.value = await request<CurrentUser>('/api/auth/me')
    loaded.value = true
  }

  async function loginWithPassword(username: string, password: string, remember = true): Promise<void> {
    const resp = await loginWithPasswordApi(username, password)
    token.value = resp.token
    setToken(resp.token, remember)
    await fetchMe(true)
  }

  /** 邮箱验证码登录/注册；返回 newUser 供页面提示。 */
  async function loginWithEmail(
    payload: { email: string; code: string; username?: string; password?: string },
    remember = true
  ): Promise<boolean> {
    const resp = await loginWithEmailApi(payload)
    token.value = resp.token
    setToken(resp.token, remember)
    await fetchMe(true)
    return resp.newUser
  }

  async function logout(): Promise<void> {
    try {
      await fetch('/api/auth/logout', { method: 'POST', headers: { Authorization: `Bearer ${token.value}` } })
    } catch {
      /* 登出失败不影响本地清理 */
    }
    clearLogin()
  }

  function clearLogin() {
    token.value = null
    user.value = null
    loaded.value = false
    setToken(null)
  }

  return { token, user, loaded, isAuthed, isAdmin, canReview, fetchMe, loginWithPassword, loginWithEmail, logout, clearLogin }
})
