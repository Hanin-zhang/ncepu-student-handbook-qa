<script setup lang="ts">
import { watch, computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import type { SessionItem } from '@/api/types'

const props = defineProps<{
  sessions: SessionItem[]
  activeId: string | null
  loading: boolean
  hasMore: boolean
  failed: boolean
  /** 纯视觉：侧栏收成图标条 */
  collapsed?: boolean
}>()
const emit = defineEmits<{
  (e: 'select', id: string): void
  (e: 'create'): void
  (e: 'remove', id: string): void
  (e: 'rename', id: string, title: string): void
  (e: 'pin', id: string): void
  (e: 'more'): void
  (e: 'toggle-collapse'): void
}>()

const root = ref<HTMLElement | null>(null)
const editingId = ref<string | null>(null)
const draft = ref('')
const inputRef = ref<HTMLInputElement | null>(null)

/** 会话搜索：只在前端按标题过滤，不发请求。 */
const searchOpen = ref(false)
const keyword = ref('')
const searchRef = ref<HTMLInputElement | null>(null)

const container = ref<HTMLElement | null>(null)
const sentinel = ref<HTMLElement | null>(null)
let observer: IntersectionObserver | undefined
let savedScroll = 0
watch(searchOpen, async open => {
  if (open) savedScroll = container.value?.scrollTop ?? 0
  await nextTick()
  if (container.value) container.value.scrollTop = open ? 0 : savedScroll
})
watch([container, sentinel, () => props.loading, () => props.failed, searchOpen], () => {
  observer?.disconnect()
  if (!container.value || !sentinel.value || props.loading || props.failed || searchOpen.value) return
  observer = new IntersectionObserver(([entry]) => {
    if (entry.isIntersecting && !props.loading && props.hasMore && !searchOpen.value) emit('more')
  }, { root: container.value, rootMargin: '0px 0px 90px' })
  observer.observe(sentinel.value)
}, { flush: 'post' })
onBeforeUnmount(() => observer?.disconnect())

/** 三点菜单：固定定位，避免被列表滚动容器裁掉。 */
const menuFor = ref<string | null>(null)
const menuPos = ref({ top: 0, left: 0 })
const MENU_W = 152
const MENU_H = 138

async function startRename(s: SessionItem) {
  editingId.value = s.sessionId
  draft.value = s.title || ''
  await nextTick()
  inputRef.value?.focus()
  inputRef.value?.select()
}

function commitRename() {
  const id = editingId.value
  if (!id) return
  const title = draft.value.trim()
  editingId.value = null
  if (title) emit('rename', id, title)
}

function cancelRename() {
  editingId.value = null
}

async function openSearch() {
  searchOpen.value = true
  await nextTick()
  searchRef.value?.focus()
}

function closeSearch() {
  searchOpen.value = false
  keyword.value = ''
}

function onSearchTool() {
  if (searchOpen.value) {
    closeSearch()
    return
  }
  if (props.collapsed) emit('toggle-collapse')
  openSearch()
}

function toggleMenu(id: string, e: MouseEvent) {
  if (menuFor.value === id) {
    menuFor.value = null
    return
  }
  const btn = e.currentTarget as HTMLElement
  const r = btn.getBoundingClientRect()
  let left = r.right - MENU_W + 10
  left = Math.max(8, Math.min(left, window.innerWidth - MENU_W - 8))
  let top = r.bottom + 4
  if (top + MENU_H > window.innerHeight - 8) top = Math.max(8, r.top - MENU_H - 4)
  menuPos.value = { top, left }
  menuFor.value = id
}

function findSession(id: string | null): SessionItem | undefined {
  return id ? props.sessions.find((s) => s.sessionId === id) : undefined
}

function isPinned(id: string): boolean {
  return !!findSession(id)?.pinnedAt
}

function onMenuRename() {
  const s = findSession(menuFor.value)
  menuFor.value = null
  if (s) startRename(s)
}

function onMenuPin() {
  const id = menuFor.value
  menuFor.value = null
  if (!id) return
  emit('pin', id)
}

function onMenuRemove() {
  const id = menuFor.value
  menuFor.value = null
  if (id) emit('remove', id)
}

function onDocPointer(e: MouseEvent) {
  if (root.value && !root.value.contains(e.target as Node)) menuFor.value = null
}
function onDocKey(e: KeyboardEvent) {
  if (e.key === 'Escape') menuFor.value = null
}
onMounted(() => {
  document.addEventListener('mousedown', onDocPointer)
  document.addEventListener('keydown', onDocKey)
})
onBeforeUnmount(() => {
  document.removeEventListener('mousedown', onDocPointer)
  document.removeEventListener('keydown', onDocKey)
})

/** 标题悬浮滚动：只有溢出时才滚，位移量按实测宽度算。 */
function onTitleEnter(e: MouseEvent) {
  const box = e.currentTarget as HTMLElement
  const inner = box.firstElementChild as HTMLElement | null
  if (!inner) return
  const over = inner.scrollWidth - box.clientWidth
  if (over <= 2) return
  inner.style.setProperty('--shift', `${-over}px`)
  inner.style.setProperty('--dur', `${Math.max(3, over / 26)}s`)
  inner.classList.add('is-scrolling')
}
function onTitleLeave(e: MouseEvent) {
  const inner = (e.currentTarget as HTMLElement).firstElementChild
  inner?.classList.remove('is-scrolling')
}

/** 时间分组：今天 / 昨天 / 7 天内 / 更早；置顶单列一组。 */
const GROUPS = [
  { key: 'today', label: '今天' },
  { key: 'yesterday', label: '昨天' },
  { key: 'week', label: '7 天内' },
  { key: 'older', label: '更早' }
] as const

function bucketOf(iso: string | null | undefined): string {
  const t = iso ? new Date(iso).getTime() : Number.NaN
  if (Number.isNaN(t)) return 'older'
  const now = new Date()
  const today = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime()
  const day = 86400000
  if (t >= today) return 'today'
  if (t >= today - day) return 'yesterday'
  if (t >= today - 7 * day) return 'week'
  return 'older'
}

const groups = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  const list = kw
    ? props.sessions.filter((s) => (s.title || '新会话').toLowerCase().includes(kw))
    : props.sessions
  const out: { key: string; label: string; items: SessionItem[] }[] = []
  const top = list.filter((s) => s.pinnedAt)
  if (top.length) out.push({ key: 'pinned', label: '置顶', items: top })
  for (const g of GROUPS) {
    const items = list.filter((s) => !s.pinnedAt && bucketOf(s.updatedAt) === g.key)
    if (items.length) out.push({ key: g.key, label: g.label, items })
  }
  return out
})
</script>

<template>
  <aside ref="root" class="side" :class="{ collapsed }">
    <header class="head">
      <RouterLink to="/handbook" target="_blank" rel="noopener" class="brand" aria-label="在新标签页打开手册速查">
        <img class="brand-logo" src="/logo-mark.png" alt="" aria-hidden="true" />
        <span class="brand-text">
          <span class="brand-name">华电手册</span>
          <span class="brand-sub">学生手册问答</span>
        </span>
      </RouterLink>
      <div class="tools">
        <button
          class="ghost tool"
          :aria-label="searchOpen ? '关闭搜索' : '搜索会话'"
          :aria-expanded="searchOpen"
          @click="onSearchTool"
        >
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" aria-hidden="true">
            <circle cx="11" cy="11" r="6" />
            <path d="M20 20l-4.2-4.2" />
          </svg>
        </button>
        <button
          class="ghost tool tool-collapse"
          :aria-label="collapsed ? '展开侧栏' : '收起侧栏'"
          :aria-expanded="!collapsed"
          @click="emit('toggle-collapse')"
        >
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <rect x="4" y="5" width="16" height="14" rx="2" />
            <path d="M10 5v14" />
          </svg>
        </button>
      </div>
    </header>

    <div v-if="searchOpen" class="search">
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" aria-hidden="true">
        <circle cx="11" cy="11" r="6" />
        <path d="M20 20l-4.2-4.2" />
      </svg>
      <input
        ref="searchRef"
        v-model="keyword"
        class="search-input"
        type="search"
        placeholder="搜索会话标题"
        aria-label="搜索会话标题"
        @keydown.esc.prevent="closeSearch"
      />
    </div>

    <button class="new-btn" :title="collapsed ? '新对话' : undefined" @click="emit('create')">
      <svg class="brush-plus" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
        <path d="M4 11.9c2.9-.8 5.8-1 8.6-.9 2.9.1 5.5.1 7.4-.4-.9 1.4-3 2.2-5.8 2.2-3.5 0-7.1-.2-10.2-.9z" />
        <path d="M12.6 3.6c.9 2.9 1 5.8.9 8.6-.1 3-.3 5.6-.8 8.2-.8-2.2-1.1-4.9-1.1-7.9 0-3.2.3-6.3 1-8.9z" />
      </svg>
      <span class="lbl">新对话</span>
    </button>

    <div ref="container" class="list">
      <div v-if="loading && !sessions.length" class="side-tip">加载中…</div>
      <div v-else-if="!sessions.length && !failed" class="side-tip">还没有会话，提问会自动创建。</div>
      <div v-else-if="!groups.length && !failed" class="side-tip">已加载的会话中没有匹配结果</div>
      <section v-for="g in groups" :key="g.key" class="group">
        <h3 class="group-title">{{ g.label }}</h3>
        <ul>
          <li
            v-for="s in g.items"
            :key="s.sessionId"
            :class="{ active: s.sessionId === activeId, pinned: !!s.pinnedAt }"
            @click="emit('select', s.sessionId)"
          >
            <svg v-if="s.pinnedAt" class="pin-mark" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M9 4h6l-1 6 3 3H7l3-3z" />
              <path d="M12 13v7" />
            </svg>
            <input
              v-if="editingId === s.sessionId"
              ref="inputRef"
              v-model="draft"
              class="title-input"
              maxlength="128"
              @click.stop
              @keydown.enter.prevent="commitRename"
              @keydown.esc.prevent="cancelRename"
              @blur="commitRename"
            />
            <div
              v-else
              class="title"
              :title="s.title || '新会话'"
              @dblclick.stop="startRename(s)"
              @mouseenter="onTitleEnter"
              @mouseleave="onTitleLeave"
            >
              <span class="title-inner">{{ s.title || '新会话' }}</span>
            </div>
            <button
              class="ghost more"
              aria-label="会话操作"
              :aria-expanded="menuFor === s.sessionId"
              @click.stop="toggleMenu(s.sessionId, $event)"
            >
              <svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                <circle cx="6" cy="12" r="1.5" />
                <circle cx="12" cy="12" r="1.5" />
                <circle cx="18" cy="12" r="1.5" />
              </svg>
            </button>
          </li>
        </ul>
      </section>
      <div v-if="searchOpen && sessions.length" class="side-tip">已搜索 {{ sessions.length }} 条会话</div>
      <button v-if="hasMore || failed" ref="sentinel" class="load-more" :disabled="loading" @click="emit('more')">
        {{ loading ? '正在加载…' : failed ? '加载失败，点击重试' : '加载更多历史会话' }}
      </button>
    </div>

    <div
      v-if="menuFor"
      class="sess-menu"
      role="menu"
      :style="{ top: `${menuPos.top}px`, left: `${menuPos.left}px` }"
    >
      <button class="ghost" role="menuitem" @click="onMenuRename">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M4 20l1-4L16 5l3 3L8 19z" />
          <path d="M14 7l3 3" />
        </svg>
        <span>重命名</span>
      </button>
      <button class="ghost" role="menuitem" @click="onMenuPin">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M9 4h6l-1 6 3 3H7l3-3z" />
          <path d="M12 13v7" />
        </svg>
        <span>{{ isPinned(menuFor) ? '取消置顶' : '置顶' }}</span>
      </button>
      <span class="menu-sep" role="separator" />
      <button class="ghost danger-text" role="menuitem" @click="onMenuRemove">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M5 7h14" />
          <path d="M10 7V5h4v2" />
          <path d="M7 7l1 12h8l1-12" />
        </svg>
        <span>删除</span>
      </button>
    </div>
  </aside>
</template>

<style scoped>
.side {
  height: 100%;
  display: flex;
  flex-direction: column;
  padding: 16px 12px 8px;
}

/* 顶部：品牌弱化，工具按钮靠右 */
.head { display: flex; align-items: center; gap: var(--s-2); padding: 0 var(--s-1) var(--s-3); }
.brand { display: flex; align-items: center; gap: var(--s-2); min-width: 0; flex: 1; }
.brand-logo {
  width: 34px;
  height: 34px;
  flex: 0 0 34px;
  object-fit: contain;
}
.brand-text { display: flex; flex-direction: column; min-width: 0; }
.brand-name {
  font-family: var(--font-display);
  font-size: var(--fs-15);
  font-weight: 600;
  letter-spacing: 0.1em;
  white-space: nowrap;
}
.brand-sub { font-size: var(--fs-12); letter-spacing: 0.04em; color: var(--ink-2); white-space: nowrap; }

.tools { display: flex; align-items: center; gap: 2px; flex: 0 0 auto; }
.side .tool {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 30px;
  min-width: 30px;
  height: 30px;
  min-height: 30px;
  padding: 0;
  color: var(--ink-2);
}
.tool svg { width: 16px; height: 16px; }

.search {
  display: flex;
  align-items: center;
  gap: var(--s-2);
  margin: 0 var(--s-1) var(--s-2);
  padding: 0 var(--s-2);
  min-height: 32px;
  border: 1px solid color-mix(in srgb, var(--rule) 70%, transparent);
  border-radius: var(--r-1);
  background: color-mix(in srgb, var(--ink) 3%, var(--paper));
  color: var(--ink-2);
}
.search svg { width: 14px; height: 14px; flex: 0 0 14px; }
.side .search-input {
  flex: 1;
  min-width: 0;
  min-height: 30px;
  padding: 0;
  border: 0;
  background: transparent;
  box-shadow: none;
  font-size: var(--fs-13);
}
.side .search-input:focus { outline: none; box-shadow: none; }

.side .new-btn {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: var(--s-2);
  width: calc(100% - var(--s-2));
  margin: 0 var(--s-1) var(--s-3);
  min-height: 43px;
  padding: 8px 12px;
  border: 1px solid var(--moss);
  border-radius: 12px;
  background: var(--moss);
  color: white;
  font-weight: 600;
  font-size: 14px;
  letter-spacing: .06em;
}
.side .new-btn:hover:not(:disabled) {
  background: #0d4334;
  border-color: #0d4334;
  color: white;
}
.side .new-btn::before,
.side .new-btn::after {
  content: '';
  position: absolute;
  border-radius: inherit;
  opacity: 0;
  pointer-events: none;
  transition: opacity 220ms ease;
}
.side .new-btn::before {
  inset: 0;
  background: radial-gradient(
    130% 150% at 28% 0%,
    color-mix(in srgb, var(--moss) 15%, transparent) 0%,
    color-mix(in srgb, var(--moss) 7%, transparent) 52%,
    transparent 100%
  );
}
.side .new-btn::after {
  inset: -1px;
  border: 1px solid color-mix(in srgb, var(--moss) 62%, transparent);
  box-shadow: 0 12px 24px -16px color-mix(in srgb, var(--moss) 75%, transparent);
}
.side .new-btn:hover:not(:disabled)::before,
.side .new-btn:hover:not(:disabled)::after,
.side .new-btn:focus-visible::before,
.side .new-btn:focus-visible::after { opacity: 1; }
.side .new-btn:active:not(:disabled) { transform: scale(0.985); }
.new-btn .lbl { position: relative; transition: transform 240ms cubic-bezier(0.16, 1, 0.3, 1); }
.new-btn:hover:not(:disabled) .lbl { transform: translateX(3px); }
.brush-plus { position: relative; width: 18px; height: 18px; flex: 0 0 18px; color: currentColor; }

.side-tip { padding: var(--s-2) var(--s-2); font-size: var(--fs-12); color: var(--ink-2); }

.load-more { display: block; padding: 12px 0; width: 100%; color: var(--moss); font-size: 13px; }
.load-more:hover { text-decoration: underline; }
.list { flex: 1; min-height: 0; overflow-y: auto; }
.group { margin-top: 16px; }
/* 分组标签：浅灰无衬线，与黑色会话标题形成明确层级（参考 DeepSeek 侧栏） */
.group-title {
  margin: 0;
  padding: 0 var(--s-3) 6px;
  font-family: var(--font-ui);
  font-size: 12px;
  font-weight: 500;
  line-height: 18px;
  letter-spacing: 0.02em;
  color: #9aa0a6;
}
.group ul { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: 2px; }
.group li {
  position: relative;
  display: flex;
  align-items: center;
  gap: var(--s-1);
  min-height: 40px;
  padding: 0 var(--s-2) 0 var(--s-3);
  border-radius: 10px;
  cursor: pointer;
}
.group li:hover { background: rgba(0, 0, 0, 0.045); }
.group li.active { background: #e9ebe8; }
.group li.active .title { font-weight: 600; color: #000; }

.pin-mark { width: 12px; height: 12px; flex: 0 0 12px; color: var(--moss); opacity: 0.85; }

/* 会话标题：黑色常规字重，悬停不变色，选中加粗 */
.title { flex: 1; min-width: 0; overflow: hidden; font-size: 14px; line-height: 1.5; color: #1a1a1a; }
/* 未悬浮：正常省略号；悬浮且溢出：整行缓慢横向滚动 */
.title-inner { display: block; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.title-inner.is-scrolling {
  display: inline-block;
  overflow: visible;
  animation: title-scroll var(--dur, 6s) linear 0.5s infinite alternate;
}
@keyframes title-scroll {
  from { transform: translateX(0); }
  to { transform: translateX(var(--shift, -40px)); }
}
.title-input { width: 100%; font-size: 14px; color: #1a1a1a; }

.side .more {
  flex: 0 0 24px;
  width: 24px;
  min-width: 24px;
  height: 24px;
  min-height: 24px;
  padding: 0;
  border-radius: 10px;
  color: #6b6b6b;
  opacity: 0;
}
.side .more svg { width: 14px; height: 14px; }
.group li:hover .more,
.group li:focus-within .more,
.side .more[aria-expanded='true'] { opacity: 1; }

/* 三点菜单：宣纸淡底 + 细墨绿分割线 */
.sess-menu {
  position: fixed;
  z-index: 60;
  width: 152px;
  padding: var(--s-1);
  display: flex;
  flex-direction: column;
  gap: 1px;
  background: var(--surface);
  border: 1px solid color-mix(in srgb, var(--moss) 20%, var(--rule));
  border-radius: var(--r-3);
  box-shadow: var(--e-3);
  animation: menu-in 150ms cubic-bezier(0.16, 1, 0.3, 1) both;
}
@keyframes menu-in {
  from { opacity: 0; transform: translateY(-4px); }
  to { opacity: 1; transform: none; }
}
.side .sess-menu button {
  display: flex;
  align-items: center;
  gap: var(--s-2);
  width: 100%;
  min-height: 34px;
  padding: 0 var(--s-2);
  font-size: var(--fs-13);
  text-align: left;
}
.sess-menu svg { width: 15px; height: 15px; flex: 0 0 15px; }
.side .sess-menu .danger-text { color: var(--danger); }
.side .sess-menu .danger-text:hover:not(:disabled) { color: var(--danger); background: var(--danger-soft); }
.menu-sep {
  height: 1px;
  margin: 3px var(--s-2);
  background: color-mix(in srgb, var(--moss) 16%, transparent);
}

@media (hover: none) {
  .side .more { opacity: 1; }
}

/* 收起态：只剩图标条 */
.side.collapsed { padding: var(--s-3) 0 var(--s-2); align-items: center; }
.side.collapsed .head { flex-direction: column; gap: var(--s-2); padding: 0 0 var(--s-3); }
.side.collapsed .brand { flex: none; justify-content: center; }
.side.collapsed .brand-text { display: none; }
.side.collapsed .tools { flex-direction: column; }
.side.collapsed .search,
.side.collapsed .list,
.side.collapsed .side-tip,
.side.collapsed .lbl { display: none; }
.side.collapsed .new-btn { width: 34px; min-width: 34px; height: 34px; min-height: 34px; padding: 0; margin: 0; }

@media (max-width: 1023px) {
  /* 抽屉形态始终展开，收起按钮让位给抽屉关闭按钮 */
  .side .tool-collapse { display: none; }
  .side.collapsed { padding: var(--s-3) var(--s-2) var(--s-2); align-items: stretch; }
  .side.collapsed .head { flex-direction: row; padding: 0 var(--s-1) var(--s-3); }
  .side.collapsed .brand { flex: 1; justify-content: flex-start; }
  .side.collapsed .brand-text { display: flex; }
  .side.collapsed .tools { flex-direction: row; }
  .side.collapsed .search { display: flex; }
  .side.collapsed .list { display: block; }
  .side.collapsed .side-tip { display: block; }
  .side.collapsed .lbl { display: inline; }
  .side.collapsed .new-btn { width: calc(100% - var(--s-2)); min-width: 0; height: auto; min-height: 38px; padding: 6px 12px; margin: 0 var(--s-1) var(--s-3); }
}

@media (max-width: 767px) {
  .group li { min-height: 44px; padding-right: var(--s-2); }
  .side .more { flex-basis: 44px; width: 44px; min-width: 44px; height: 44px; min-height: 44px; }
  .side .tool { width: 44px; min-width: 44px; height: 44px; min-height: 44px; }
  .search { min-height: 44px; }
  .side .search-input { min-height: 42px; font-size: var(--fs-16); }
  .sess-menu button { min-height: 44px; }
}

@media (prefers-reduced-motion: reduce) {
  .title-inner.is-scrolling { animation: none; }
  .side .sess-menu { animation: none; }
  .new-btn .lbl,
  .side .new-btn::before,
  .side .new-btn::after { transition: none; }
}
</style>
