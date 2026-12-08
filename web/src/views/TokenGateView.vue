<script setup lang="ts">
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { ApiError } from '@/api/client'

/**
 * 登录页不在本次范围内。这里只做两件事：
 * 1) 给开发联调一个注入 JWT 的入口（拿到 token 后存 localStorage）；
 * 2) 提供一个最小的账号密码调用，便于本地直接进系统。
 * 正式登录页（P11）后续会替换本文件。
 */
const auth = useAuthStore()
const router = useRouter()
const route = useRoute()
const username = ref('')
const password = ref('')
const rawToken = ref('')
const error = ref<string | null>(null)
const loading = ref(false)

async function go() {
  error.value = null
  loading.value = true
  try {
    if (rawToken.value.trim()) {
      auth.saveToken(rawToken.value)
      await auth.fetchMe(true)
    } else {
      await auth.loginWithPassword(username.value, password.value)
    }
    const redirect = (route.query.redirect as string) || '/chat'
    router.replace(redirect)
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : '登录失败'
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="gate">
    <div class="card gate-card">
      <h1 class="gate-title">华电学生手册问答</h1>
      <p class="muted gate-sub">登录页待实现（本次范围外）。这里提供开发联调入口。</p>

      <label class="field">
        <span>账号</span>
        <input v-model="username" autocomplete="username" placeholder="admin" />
      </label>
      <label class="field">
        <span>密码</span>
        <input v-model="password" type="password" autocomplete="current-password" @keyup.enter="go" />
      </label>
      <button class="primary" :disabled="loading" @click="go">{{ loading ? '登录中…' : '登录' }}</button>

      <details class="token-box">
        <summary class="muted">或直接粘贴 JWT（联调用）</summary>
        <textarea v-model="rawToken" rows="3" placeholder="eyJ..."></textarea>
      </details>

      <p v-if="error" class="gate-error">{{ error }}</p>
    </div>
  </div>
</template>

<style scoped>
.gate { height: 100%; display: grid; place-items: center; background: var(--bg-soft); }
.gate-card { width: 360px; display: flex; flex-direction: column; gap: 10px; }
.gate-title { font-size: 18px; margin: 0; }
.gate-sub { margin: 0 0 6px; font-size: 12px; }
.field { display: flex; flex-direction: column; gap: 4px; font-size: 13px; color: var(--text-2); }
.token-box { font-size: 12px; }
.token-box textarea { width: 100%; margin-top: 6px; font-size: 12px; }
.gate-error { color: var(--danger); margin: 4px 0 0; font-size: 13px; }
</style>
