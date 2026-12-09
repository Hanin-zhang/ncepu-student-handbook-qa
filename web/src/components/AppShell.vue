<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter, RouterLink, RouterView } from 'vue-router'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()

const nav = [
  { to: '/admin/documents', label: '文档管理' },
  { to: '/admin/banned-words', label: '违禁词' },
  { to: '/admin/chat-logs', label: '问答日志' },
  { to: '/admin/audit-logs', label: '审计日志' },
  { to: '/admin/health', label: '系统健康' }
]

const displayName = computed(() => auth.user?.displayName || auth.user?.username || '未登录')

async function onLogout() {
  await auth.logout()
  router.replace({ name: 'login' })
}
</script>

<template>
  <div class="shell">
    <aside class="sider">
      <div class="brand">华电手册 · 管理后台</div>
      <nav>
        <RouterLink v-for="item in nav" :key="item.to" :to="item.to" :class="{ active: route.path === item.to }">
          {{ item.label }}
        </RouterLink>
      </nav>
      <div class="sider-foot">
        <RouterLink to="/chat" class="muted">← 去问答页</RouterLink>
      </div>
    </aside>
    <div class="main">
      <header class="topbar">
        <div class="muted">{{ route.meta.title || '' }}</div>
        <div class="topbar-right">
          <span class="muted">{{ displayName }}</span>
          <button class="ghost" @click="onLogout">退出</button>
        </div>
      </header>
      <RouterView />
    </div>
  </div>
</template>

<style scoped>
.shell { display: flex; height: 100%; }
.sider { width: 208px; background: var(--bg-sider); border-right: 1px solid var(--border); display: flex; flex-direction: column; }
.brand { padding: 16px 16px 12px; font-weight: 600; }
nav { display: flex; flex-direction: column; padding: 0 8px; gap: 2px; flex: 1; }
nav a { padding: 8px 12px; border-radius: var(--radius-sm); color: var(--text-2); }
nav a:hover { background: rgba(0, 0, 0, 0.04); }
nav a.active { background: #fff; color: var(--brand); box-shadow: var(--shadow); }
.sider-foot { padding: 12px 16px; font-size: 12px; }
.main { flex: 1; display: flex; flex-direction: column; min-width: 0; }
.topbar { height: 48px; border-bottom: 1px solid var(--border); display: flex; align-items: center; justify-content: space-between; padding: 0 20px; }
.topbar-right { display: flex; align-items: center; gap: 10px; }
</style>
