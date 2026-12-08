import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import { getToken, setToken, request } from '@/api/client'
import type { CurrentUser, LoginResp } from '@/api/types'

/** 登录页未实现（本次范围外），这里只负责持有 token 与当前用户。 */
export const useAuthStore = defineStore('auth', () => {
  const token = ref<string | null>(getToken())
  const user = ref<CurrentUser | null>(null)
  const loaded = ref(false)

  const isAuthed = computed(() => !!token.value)
  const isAdmin = computed(() => (user.value?.roles ?? []).includes('ADMIN'))

  async function fetchMe(force = false): Promise<void> {
    if (loaded.value && !force) return
    user.value = await request<CurrentUser>('/api/auth/me')
    loaded.value = true
  }

  async function loginWithPassword(username: string, password: string): Promise<void> {
    const resp = await request<LoginResp>('/api/auth/login', {
      method: 'POST',
      body: { username, password }
    })
    token.value = resp.token
    setToken(resp.token)
    await fetchMe(true)
  }

  function saveToken(raw: string): void {
    token.value = raw.trim()
    setToken(token.value)
    loaded.value = false
  }

  async function logout(): Promise<void> {
    try {
      await fetch('/api/auth/logout', { method: 'POST', headers: { Authorization: `Bearer ${token.value}` } })
    } catch {
      /* 登出失败不影响本地清理 */
    }
    token.value = null
    user.value = null
    loaded.value = false
    setToken(null)
  }

  return { token, user, loaded, isAuthed, isAdmin, fetchMe, loginWithPassword, saveToken, logout }
})
