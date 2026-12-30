<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter, RouterLink, RouterView } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import UserMenu from '@/components/UserMenu.vue'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()

const nav = [
  { to: '/admin/documents', label: '文档管理', icon: 'doc' },
  { to: '/admin/banned-words', label: '违禁词', icon: 'ban' },
  { to: '/admin/chat-logs', label: '问答日志', icon: 'chat' },
  { to: '/admin/reviews', label: '回答审核', icon: 'review' },
  { to: '/admin/feedback', label: '反馈管理', icon: 'feedback' },
  { to: '/admin/audit-logs', label: '审计日志', icon: 'list' },
  { to: '/admin/health', label: '系统健康', icon: 'pulse' }
]

const visibleNav = computed(() => auth.isAdmin ? nav : nav.filter(item => item.icon === 'review'))
const displayName = computed(() => auth.user?.displayName || auth.user?.username || '未登录')

/** 纯视觉状态：桌面导航折叠、移动端导航抽屉。 */
const collapsed = ref(false)
const drawerOpen = ref(false)

function toggleCollapsed() {
  collapsed.value = !collapsed.value
}
function openNav() {
  drawerOpen.value = true
}
function closeNav() {
  drawerOpen.value = false
}

async function onLogout() {
  await auth.logout()
  router.replace({ name: 'login' })
}
</script>

<template>
  <div class="shell app-surface" :class="{ collapsed, 'nav-open': drawerOpen }">
    <div class="scrim" aria-hidden="true" @click="closeNav" />

    <aside class="sider">
      <div class="brand">
        <img class="brand-logo" src="/logo-mark.png" alt="" aria-hidden="true" />
        <span class="brand-text">
          <span class="brand-name">华电手册</span>
          <span class="brand-sub">管理后台</span>
        </span>
        <button class="ghost drawer-close" aria-label="关闭导航" @click="closeNav">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
            <path d="M6 6l12 12M18 6L6 18" />
          </svg>
        </button>
      </div>

      <nav>
        <RouterLink
          v-for="item in visibleNav"
          :key="item.to"
          :to="item.to"
          :class="{ active: route.path === item.to }"
          :title="collapsed ? item.label : undefined"
          @click="closeNav"
        >
          <svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <template v-if="item.icon === 'doc'">
              <path d="M7 3h7l4 4v14H7z" />
              <path d="M14 3v4h4" />
            </template>
            <template v-else-if="item.icon === 'ban'">
              <circle cx="12" cy="12" r="8" />
              <path d="M7 17 17 7" />
            </template>
            <template v-else-if="item.icon === 'chat'">
              <path d="M4 5h16v11H9l-5 4z" />
            </template>
            <template v-else-if="item.icon === 'review'">
              <path d="M12 3 4 6v6c0 4 4 7 8 9 4-2 8-5 8-9V6zM8.5 12l2.5 2.5L16 9" />
            </template>
            <template v-else-if="item.icon === 'feedback'">
              <path d="M8 18H5a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2h-6l-5 3z" />
              <path d="m8 11 3 3 5-6" />
            </template>
            <template v-else-if="item.icon === 'list'">
              <path d="M5 4h14v16H5z" />
              <path d="M9 9h6M9 13h6" />
            </template>
            <template v-else>
              <path d="M3 12h4l2-5 3 10 2-5h7" />
            </template>
          </svg>
          <span class="nav-label">{{ item.label }}</span>
        </RouterLink>
      </nav>

      <div class="sider-foot">
        <button
          class="ghost foot-btn collapse"
          :aria-label="collapsed ? '展开导航' : '折叠导航'"
          :aria-expanded="!collapsed"
          @click="toggleCollapsed"
        >
          <svg class="ic chevron" :class="{ flipped: collapsed }" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M14 6l-6 6 6 6" />
          </svg>
          <span class="nav-label">{{ collapsed ? '展开' : '折叠' }}</span>
        </button>
        <RouterLink to="/chat" class="foot-btn" @click="closeNav">
          <svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M11 6l-5 6 5 6" />
            <path d="M6 12h12" />
          </svg>
          <span class="nav-label">去问答页</span>
        </RouterLink>
      </div>

      <div class="sider-me">
        <UserMenu :name="displayName" :compact="collapsed" @logout="onLogout" />
      </div>
    </aside>

    <div class="main">
      <header class="topbar">
        <button class="menu-toggle" aria-label="打开导航" :aria-expanded="drawerOpen" @click="openNav">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
            <path d="M4 7h16M4 12h16M4 17h16" />
          </svg>
        </button>
        <span class="crumb">管理后台</span>
      </header>
      <main class="content" data-reveal>
        <RouterView />
      </main>
    </div>
  </div>
</template>

<style scoped>
.shell { display: flex; height: 100%; overflow: hidden; background: var(--paper); }

.sider {
  width: 216px;
  flex: 0 0 216px;
  display: flex;
  flex-direction: column;
  background: color-mix(in srgb, var(--ink) 3%, var(--paper));
  border-right: 1px solid color-mix(in srgb, var(--rule) 60%, transparent);
}
.shell.collapsed .sider { width: 64px; flex-basis: 64px; }

.brand { display: flex; align-items: center; gap: var(--s-3); min-height: 64px; padding: var(--s-3) var(--s-4); }
.brand-logo {
  width: 34px;
  height: 34px;
  flex: 0 0 34px;
  object-fit: contain;
}
.brand-text { display: flex; flex-direction: column; min-width: 0; }
.brand-name { font-family: var(--font-display); font-size: var(--fs-15); font-weight: 600; letter-spacing: 0.02em; white-space: nowrap; }
.brand-sub { font-size: var(--fs-12); color: var(--ink-2); white-space: nowrap; }
.shell.collapsed .brand-text { display: none; }
.shell.collapsed .brand { justify-content: center; padding-inline: 0; }

.drawer-close { display: none; margin-left: auto; align-items: center; justify-content: center; padding: 0; }
.drawer-close svg { width: 18px; height: 18px; }

nav { flex: 1; min-height: 0; overflow-y: auto; display: flex; flex-direction: column; gap: 2px; padding: var(--s-2); }
nav a {
  display: flex;
  align-items: center;
  gap: var(--s-3);
  min-height: 40px;
  padding: 0 var(--s-3);
  border-left: 2px solid transparent;
  border-radius: var(--r-1);
  color: var(--ink-2);
  font-size: var(--fs-13);
}
nav a:hover { background: color-mix(in srgb, var(--ink) 4%, transparent); color: var(--ink); }
nav a.active { border-left-color: var(--moss); color: var(--ink); font-weight: 600; }
nav a.active .ic { color: var(--moss); }

.ic { width: 18px; height: 18px; flex: 0 0 18px; }

.shell.collapsed nav a { justify-content: center; padding: 0; }
.shell.collapsed .nav-label { display: none; }

.sider-foot { display: flex; flex-direction: column; gap: 2px; padding: var(--s-2); border-top: 1px solid color-mix(in srgb, var(--rule) 55%, transparent); }
.sider-me { padding: var(--s-2); border-top: 1px solid color-mix(in srgb, var(--rule) 55%, transparent); }
.shell.collapsed .sider-me { padding: var(--s-2) 0; }
.foot-btn {
  display: flex;
  align-items: center;
  justify-content: flex-start;
  gap: var(--s-3);
  min-height: 36px;
  padding: 0 var(--s-3);
  border: 0;
  border-radius: var(--r-1);
  background: transparent;
  color: var(--ink-2);
  font-size: var(--fs-13);
}
.foot-btn:hover { background: color-mix(in srgb, var(--ink) 4%, transparent); color: var(--ink); }
.chevron { transition: transform 180ms ease; }
.chevron.flipped { transform: rotate(180deg); }
.shell.collapsed .foot-btn { justify-content: center; padding: 0; }

.main { flex: 1; min-width: 0; display: flex; flex-direction: column; }
.topbar {
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  gap: var(--s-3);
  height: 48px;
  padding: 0 var(--s-6);
}
.menu-toggle { display: none; align-items: center; justify-content: center; padding: 0; }
.menu-toggle svg { width: 20px; height: 20px; }
.crumb { display: none; font-size: var(--fs-13); color: var(--ink-2); }
.content { flex: 1; min-height: 0; overflow-y: auto; }
.content:has(dialog[open]) { overflow: hidden; }

.scrim { display: none; }

/* 桌面端顶栏没有内容（用户信息在侧栏底部），只在窄屏留菜单按钮 */
@media (min-width: 1024px) {
  .topbar { display: none; }
}

@media (max-width: 1023px) {
  .shell { height: 100dvh; }

  .sider {
    position: fixed;
    inset: 0 auto 0 0;
    z-index: 40;
    width: min(280px, 84vw);
    flex: none;
    transform: translateX(-100%);
    transition: transform 220ms cubic-bezier(0.16, 1, 0.3, 1);
    box-shadow: var(--e-3);
  }
  .shell.nav-open .sider { transform: none; }

  /* 抽屉形态下忽略折叠态，避免出现宽度 64 的抽屉 */
  .shell.collapsed .sider { width: min(280px, 84vw); flex: none; }
  .shell.collapsed .brand-text { display: flex; }
  .shell.collapsed .brand { justify-content: flex-start; padding: var(--s-3) var(--s-4); }
  .shell.collapsed nav a { justify-content: flex-start; padding: 0 var(--s-3); }
  .shell.collapsed .nav-label { display: inline; }
  .shell.collapsed .foot-btn { justify-content: flex-start; padding: 0 var(--s-3); }
  .collapse { display: none; }

  .scrim {
    display: block;
    position: fixed;
    inset: 0;
    z-index: 30;
    background: rgba(35, 32, 25, 0.34);
    opacity: 0;
    pointer-events: none;
    transition: opacity 200ms ease;
  }
  .shell.nav-open .scrim { opacity: 1; pointer-events: auto; }

  .menu-toggle { display: inline-flex; width: 40px; min-width: 40px; height: 40px; min-height: 40px; }
  .drawer-close { display: inline-flex; width: 40px; min-width: 40px; height: 40px; min-height: 40px; }
  .crumb { display: inline; }
  .topbar { padding: 0 var(--s-4); }
  nav a { min-height: 48px; }
  .foot-btn { min-height: 44px; }
}

@media (max-width: 767px) {
  .topbar { padding: 0 var(--s-4); }
}

@media (prefers-reduced-motion: reduce) {
  .sider,
  .scrim,
  .chevron { transition: none; }
}
</style>
