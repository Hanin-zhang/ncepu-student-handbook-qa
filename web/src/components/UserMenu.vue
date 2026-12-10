<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'

const props = defineProps<{ name: string; isAdmin?: boolean; compact?: boolean }>()
const emit = defineEmits<{ (e: 'admin'): void; (e: 'logout'): void }>()

const open = ref(false)
const root = ref<HTMLElement | null>(null)

const initial = computed(() => (props.name || '?').trim().slice(0, 1).toUpperCase())

function onDocClick(e: MouseEvent) {
  if (root.value && !root.value.contains(e.target as Node)) open.value = false
}
onMounted(() => document.addEventListener('mousedown', onDocClick))
onBeforeUnmount(() => document.removeEventListener('mousedown', onDocClick))

function pick(kind: 'admin' | 'logout') {
  open.value = false
  if (kind === 'admin') emit('admin')
  else emit('logout')
}
</script>

<template>
  <div ref="root" class="me" :class="{ compact }">
    <button
      class="me-trigger"
      :title="compact ? name : undefined"
      :aria-expanded="open"
      aria-haspopup="menu"
      @click="open = !open"
    >
      <span class="me-avatar" aria-hidden="true">{{ initial }}</span>
      <span class="me-name">{{ name }}</span>
      <svg class="me-dots" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
        <circle cx="5" cy="12" r="1.6" />
        <circle cx="12" cy="12" r="1.6" />
        <circle cx="19" cy="12" r="1.6" />
      </svg>
    </button>

    <div v-if="open" class="me-menu" role="menu">
      <button v-if="isAdmin" class="ghost" role="menuitem" @click="pick('admin')">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M4 5h16v11H9l-5 4z" />
        </svg>
        <span>管理后台</span>
      </button>
      <button class="ghost" role="menuitem" @click="pick('logout')">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M10 5H6v14h4" />
          <path d="M14 8l4 4-4 4" />
          <path d="M18 12H10" />
        </svg>
        <span>退出登录</span>
      </button>
    </div>
  </div>
</template>

<style scoped>
.me { position: relative; }

.me-trigger {
  display: flex;
  align-items: center;
  gap: var(--s-2);
  width: 100%;
  min-height: 40px;
  padding: var(--s-1) var(--s-2);
  border-color: transparent;
  background: transparent;
  color: var(--ink-2);
  font-size: var(--fs-13);
  text-align: left;
}
.me-trigger:hover:not(:disabled) {
  background: color-mix(in srgb, var(--ink) 4%, transparent);
  border-color: transparent;
  color: var(--ink);
}
.me-avatar {
  flex: 0 0 26px;
  width: 26px;
  height: 26px;
  display: grid;
  place-items: center;
  border-radius: var(--r-1);
  background: color-mix(in srgb, var(--moss) 12%, var(--surface));
  color: var(--moss);
  font-family: var(--font-display);
  font-size: var(--fs-13);
  line-height: 1;
}
.me-name { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.me-dots { flex: 0 0 16px; width: 16px; height: 16px; opacity: 0.55; }

.me.compact .me-trigger { justify-content: center; padding: var(--s-1) 0; }
.me.compact .me-name,
.me.compact .me-dots { display: none; }

.me-menu {
  position: absolute;
  left: 0;
  bottom: calc(100% + var(--s-1));
  z-index: 30;
  min-width: 148px;
  padding: var(--s-1);
  display: flex;
  flex-direction: column;
  gap: 2px;
  background: var(--surface);
  border: 1px solid var(--rule);
  border-radius: var(--r-3);
  box-shadow: var(--e-3);
}
.me.compact .me-menu { left: 50%; transform: translateX(-50%); }
.me-menu button {
  display: flex;
  align-items: center;
  gap: var(--s-2);
  width: 100%;
  min-height: 36px;
  padding: 0 var(--s-2);
  font-size: var(--fs-13);
  text-align: left;
}
.me-menu svg { width: 16px; height: 16px; flex: 0 0 16px; }

@media (max-width: 1023px) {
  /* 窄屏侧栏是抽屉，始终展开 */
  .me.compact .me-trigger { justify-content: flex-start; padding: var(--s-1) var(--s-2); }
  .me.compact .me-name { display: block; }
  .me.compact .me-dots { display: block; }
  .me.compact .me-menu { left: 0; transform: none; }
}

@media (max-width: 767px) {
  .me-trigger { min-height: 44px; }
  .me-menu button { min-height: 44px; }
}
</style>
