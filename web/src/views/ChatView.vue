<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import SessionSidebar from '@/components/chat/SessionSidebar.vue'
import MessageItem, { type UiMessage } from '@/components/chat/MessageItem.vue'
import ModelPicker from '@/components/chat/ModelPicker.vue'
import { createSession, deleteSession, listMessages, listSessions, renameSession } from '@/api/chatApi'
import { streamChat, type SseEvent } from '@/api/chat'
import { ApiError, newTraceId } from '@/api/client'
import { useAuthStore } from '@/stores/auth'
import { useModelStore } from '@/stores/models'
import type { MessageItem as ApiMessage, SessionItem } from '@/api/types'

const auth = useAuthStore()
const models = useModelStore()
const router = useRouter()

const MAX_LEN = 500

const sessions = ref<SessionItem[]>([])
const sessionsLoading = ref(false)
const activeId = ref<string | null>(null)
const messages = ref<UiMessage[]>([])
const draft = ref('')
const inputError = ref<string | null>(null)
const banner = ref<string | null>(null)
const streaming = ref(false)
const thinkingSeconds = ref(0)
let thinkingTimer: number | undefined
const notice = ref<string | null>(null)
const listRef = ref<HTMLElement | null>(null)

let controller: AbortController | null = null
/**
 * 打字机：原文先进 raw，再按帧逐步写进 content。
 * 注意：messages 是 reactive 数组，push 进去的对象读出来是 Proxy，
 * 所以必须持有数组里的那个引用（见 send()），不能拿原始对象去改。
 */
let typeRaf = 0

function pumpTypewriter() {
  if (typeRaf) return
  const step = () => {
    typeRaf = 0
    let active = false
    for (const m of messages.value) {
      if (m.role !== 'ASSISTANT') continue
      const raw = m.raw ?? ''
      if (raw.length <= m.content.length) continue
      active = true
      const backlog = raw.length - m.content.length
      // 积压越多写得越快：40 字以内 1 字/帧，积压大时提速，避免落后原文
      const take = Math.min(backlog, Math.max(1, Math.ceil(backlog / 24)))
      m.content = raw.slice(0, m.content.length + take)
    }
    if (active) typeRaf = requestAnimationFrame(step)
  }
  typeRaf = requestAnimationFrame(step)
}

const activeSession = computed(() => sessions.value.find((s) => s.sessionId === activeId.value) ?? null)
/** 会话级模型；没有会话时用清单里的默认模型。 */
const currentModel = computed(() => activeSession.value?.modelId ?? models.list.defaultModel ?? null)
const canSend = computed(() => !streaming.value && draft.value.trim().length > 0)

function toUi(m: ApiMessage): UiMessage {
  return {
    id: m.messageId,
    role: m.role,
    content: m.content ?? '',
    status: m.status,
    refusalReason: m.refusalReason,
    citations: m.citations ?? [],
    latencyMs: m.latencyMs,
    createdAt: m.createdAt
  }
}

async function scrollToBottom() {
  await nextTick()
  if (listRef.value) listRef.value.scrollTop = listRef.value.scrollHeight
}

async function loadSessions() {
  sessionsLoading.value = true
  try {
    const page = await listSessions(1, 50)
    sessions.value = page.items
    if (!activeId.value && page.items.length) await selectSession(page.items[0].sessionId)
  } catch (e) {
    banner.value = e instanceof ApiError ? e.message : '会话列表加载失败'
  } finally {
    sessionsLoading.value = false
  }
}

async function selectSession(id: string) {
  if (streaming.value) return
  activeId.value = id
  banner.value = null
  try {
    const page = await listMessages(id, 1, 100)
    messages.value = page.items.map(toUi)
    await scrollToBottom()
  } catch (e) {
    banner.value = e instanceof ApiError ? e.message : '消息加载失败'
  }
}

/** R-26：手动改标题；本地先更新，失败再回滚。 */
async function onRenameSession(id: string, title: string) {
  const target = sessions.value.find((s) => s.sessionId === id)
  const previous = target?.title
  if (target) {
    target.title = title
    target.titleSource = 'USER'
  }
  try {
    const resp = await renameSession(id, title)
    if (target) target.title = resp.title
  } catch (e) {
    if (target && previous !== undefined) target.title = previous
    banner.value = e instanceof ApiError ? e.message : '重命名失败'
  }
}

function startNewChat() {
  if (streaming.value) return
  activeId.value = null
  messages.value = []
  inputError.value = null
}

/** 移动端会话抽屉：纯视觉状态，不参与任何业务判断。 */
const drawerOpen = ref(false)
function openDrawer() {
  drawerOpen.value = true
}
function closeDrawer() {
  drawerOpen.value = false
}
function onSelectSession(id: string) {
  closeDrawer()
  selectSession(id)
}
function onNewChat() {
  closeDrawer()
  startNewChat()
}

/** 模型是会话级：切换模型 = 以该模型新建会话（空会话直接替换，避免堆积）。 */
async function onModelSelect(id: string) {
  if (streaming.value) return
  const previous = activeSession.value
  try {
    if (previous && previous.messageCount === 0) await deleteSession(previous.sessionId)
    const created = await createSession(null, id)
    await loadSessions()
    await selectSession(created.sessionId)
    notice.value = '已切换模型并开启新会话'
    setTimeout(() => (notice.value = null), 2500)
  } catch (e) {
    banner.value = e instanceof ApiError ? e.message : '切换模型失败'
  }
}

async function onRemoveSession(id: string) {
  if (streaming.value) return
  try {
    await deleteSession(id)
    if (activeId.value === id) {
      activeId.value = null
      messages.value = []
    }
    await loadSessions()
  } catch (e) {
    banner.value = e instanceof ApiError ? e.message : '删除会话失败'
  }
}

function handleEvent(ev: SseEvent, placeholder: UiMessage) {
  switch (ev.event) {
    case 'started':
      placeholder.id = ev.data.messageId
      break
    case 'content':
      placeholder.raw = (placeholder.raw ?? '') + ev.data.delta
      pumpTypewriter()
      break
    case 'citation':
      placeholder.citations = ev.data.citations ?? []
      break
    case 'refusal':
      // 拒答要清空已流出的草稿，只显示引导语
      placeholder.raw = ev.data.message
      placeholder.content = ev.data.message
      placeholder.status = 'REFUSED'
      placeholder.refusalReason = ev.data.reason
      placeholder.citations = []
      break
    case 'error':
      placeholder.status = 'ERROR'
      placeholder.errorCode = ev.data.code
      placeholder.errorMessage = ev.data.message
      break
    case 'done': {
      if (placeholder.status === 'STREAMING') placeholder.status = 'OK'
      // 兜底：极短答案或标签页后台 rAF 被暂停时，避免停在半截/空白
      const target = placeholder
      window.setTimeout(() => {
        if ((target.raw?.length ?? 0) > target.content.length) target.content = target.raw ?? ''
      }, 1500)
      break
    }
    default:
      break // ping：仅判活
  }
  scrollToBottom()
}

async function send() {
  const question = draft.value.trim()
  if (!question || streaming.value) return
  if ([...question].length > MAX_LEN) {
    inputError.value = `问题超过 ${MAX_LEN} 字，请缩短`
    return
  }
  inputError.value = null
  banner.value = null

  let sessionId = activeId.value
  try {
    if (!sessionId) {
      const created = await createSession(null, currentModel.value)
      sessionId = created.sessionId
      activeId.value = sessionId
    }
  } catch (e) {
    banner.value = e instanceof ApiError ? e.message : '创建会话失败'
    return
  }

  messages.value.push({ id: `u-${Date.now()}`, role: 'USER', content: question, status: 'OK', citations: [] })
  const placeholder: UiMessage = {
    id: `a-${Date.now()}`,
    role: 'ASSISTANT',
    content: '',
    status: 'STREAMING',
    citations: []
  }
  messages.value.push(placeholder)
  // 必须用数组里的那个（Vue 会包一层 Proxy），直接改原始对象不会触发渲染
  const live = messages.value[messages.value.length - 1]
  draft.value = ''
  streaming.value = true
  thinkingSeconds.value = 0
  window.clearInterval(thinkingTimer)
  thinkingTimer = window.setInterval(() => {
    if (placeholder.content) return
    thinkingSeconds.value += 1
  }, 1000)
  await scrollToBottom()

  controller = new AbortController()
  try {
    await streamChat(sessionId, question, newTraceId(), controller.signal, {
      onEvent: (ev) => handleEvent(ev, live),
      onPrepareError: (err) => {
        live.status = 'ERROR'
        live.errorCode = String(err.code)
        live.errorMessage = err.message
      }
    })
  } catch (e) {
    if (controller.signal.aborted) {
      live.status = 'ABORTED'
    } else {
      live.status = 'ERROR'
      live.errorMessage = e instanceof Error ? e.message : '连接中断'
    }
  } finally {
    streaming.value = false
    window.clearInterval(thinkingTimer)
    controller = null
    await loadSessions()
    await scrollToBottom()
  }
}

function stop() {
  controller?.abort()
}

function onKeydown(e: KeyboardEvent) {
  if (e.key === 'Enter' && !e.shiftKey) {
    e.preventDefault()
    send()
  }
}

watch(draft, () => {
  if (inputError.value) inputError.value = null
})

onMounted(async () => {
  await models.ensure()
  await loadSessions()
})
</script>

<template>
  <div class="chat app-surface" :class="{ 'is-drawer-open': drawerOpen }">
    <div class="scrim" aria-hidden="true" @click="closeDrawer" />

    <div class="side-wrap">
      <SessionSidebar
        :sessions="sessions"
        :active-id="activeId"
        :loading="sessionsLoading"
        @select="onSelectSession"
        @create="onNewChat"
        @remove="onRemoveSession"
        @rename="onRenameSession"
      />
      <button class="drawer-close" aria-label="关闭会话列表" @click="closeDrawer">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
          <path d="M6 6l12 12M18 6L6 18" />
        </svg>
      </button>
    </div>

    <section class="main">
      <header class="topbar">
        <button
          class="menu-toggle"
          aria-label="打开会话列表"
          :aria-expanded="drawerOpen"
          @click="openDrawer"
        >
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
            <path d="M4 7h16M4 12h16M4 17h16" />
          </svg>
        </button>
        <div class="topbar-title">{{ activeSession?.title || '新对话' }}</div>
        <div class="topbar-right">
          <span class="user">{{ auth.user?.displayName || auth.user?.username }}</span>
          <button v-if="auth.isAdmin" class="ghost" @click="router.push('/admin/documents')">管理后台</button>
          <button class="ghost" @click="auth.logout().then(() => router.replace('/login'))">退出</button>
        </div>
      </header>

      <div v-if="banner" class="banner">{{ banner }}</div>
      <div v-if="notice" class="notice">{{ notice }}</div>

      <div ref="listRef" class="messages">
        <div class="thread" data-reveal>
          <div v-if="!messages.length" class="welcome">
            <h2>你好，我是学生手册助手</h2>
            <p>可以问我转专业、学籍、奖助学金、住宿等问题，答案会附带手册出处。</p>
          </div>
          <MessageItem
            v-for="m in messages"
            :key="m.id"
            :message="m"
            :thinking-seconds="thinkingSeconds"
            :typing="m.role === 'ASSISTANT' && ((m.raw?.length ?? 0) > m.content.length || m.status === 'STREAMING')"
          />
        </div>
      </div>

      <div class="composer-wrap">
        <div class="composer">
          <textarea
            v-model="draft"
            class="composer-input"
            rows="3"
            aria-label="输入问题"
            :placeholder="`输入问题，回车发送（上限 ${MAX_LEN} 字）`"
            @keydown="onKeydown"
          />
          <div class="composer-bar">
            <ModelPicker
              :models="models.list.models"
              :current="currentModel"
              :disabled="streaming"
              @select="onModelSelect"
            />
            <div class="composer-right">
              <span v-if="inputError" class="input-error" role="alert">{{ inputError }}</span>
              <span class="count">{{ [...draft].length }}/{{ MAX_LEN }}</span>
              <button v-if="streaming" class="ghost stop" @click="stop">停止生成</button>
              <button v-else class="primary" :disabled="!canSend" @click="send">发送</button>
            </div>
          </div>
        </div>
      </div>
    </section>
  </div>
</template>

<style scoped>
.chat { display: flex; height: 100%; overflow: hidden; background: var(--paper); }

/* 会话侧栏：桌面常驻，窄屏抽屉 */
.side-wrap {
  position: relative;
  flex: 0 0 264px;
  width: 264px;
  min-height: 0;
  border-right: 1px solid var(--rule);
  background: var(--paper);
}
.drawer-close { display: none; }
.scrim { display: none; }

.main { flex: 1; min-width: 0; display: flex; flex-direction: column; }

/* 顶栏 */
.topbar {
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  gap: var(--s-3);
  height: 56px;
  padding: 0 var(--s-6);
  border-bottom: 1px solid var(--rule);
}
.menu-toggle { display: none; align-items: center; justify-content: center; padding: 0; }
.menu-toggle svg { width: 20px; height: 20px; }
.topbar-title {
  flex: 1;
  min-width: 0;
  font-size: var(--fs-13);
  color: var(--ink-2);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.topbar-right { display: flex; align-items: center; gap: var(--s-2); }
.user { font-size: var(--fs-13); color: var(--ink-2); }

.banner,
.notice {
  flex: 0 0 auto;
  margin: var(--s-3) var(--s-6) 0;
  padding: var(--s-2) var(--s-3);
  border: 1px solid;
  border-radius: var(--r-1);
  font-size: var(--fs-13);
}
.banner { border-color: color-mix(in srgb, var(--danger) 32%, var(--rule)); background: var(--danger-soft); color: var(--danger); }
.notice { border-color: color-mix(in srgb, var(--moss) 26%, var(--rule)); background: var(--brand-soft); color: var(--moss); }

/* 消息区 */
.messages { flex: 1; min-height: 0; overflow-y: auto; padding: var(--s-6) var(--s-6) var(--s-2); }
.thread { width: 100%; max-width: 760px; margin: 0 auto; }

.welcome { max-width: 30em; margin: 13vh auto var(--s-8); text-align: center; }
.welcome h2 {
  margin: 0 0 var(--s-2);
  font-family: var(--font-display);
  font-size: var(--fs-28);
  font-weight: 600;
  letter-spacing: 0.01em;
}
.welcome p { margin: 0; font-size: var(--fs-15); line-height: 1.85; color: var(--ink-2); }

/* 输入条：本页唯一焦点 */
.composer-wrap { flex: 0 0 auto; padding: var(--s-3) var(--s-6) var(--s-6); }
.composer {
  max-width: 760px;
  margin: 0 auto;
  padding: var(--s-3) var(--s-3) var(--s-2);
  background: var(--surface);
  border: 1px solid var(--rule);
  border-radius: var(--r-2);
  box-shadow: var(--e-2);
}
.composer:focus-within {
  border-color: var(--moss);
  box-shadow: var(--e-2), 0 0 0 3px color-mix(in srgb, var(--moss) 14%, transparent);
}
.composer .composer-input {
  display: block;
  width: 100%;
  min-height: 72px;
  max-height: 220px;
  padding: var(--s-1) var(--s-2);
  border: 0;
  background: transparent;
  box-shadow: none;
  font-size: var(--fs-15);
  line-height: 1.7;
  resize: none;
}
.composer .composer-input:focus { border: 0; box-shadow: none; }
.composer-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--s-3);
  margin-top: var(--s-1);
}
.composer-right { display: flex; align-items: center; justify-content: flex-end; gap: var(--s-3); min-width: 0; }
.input-error { color: var(--danger); font-size: var(--fs-12); }
.count { color: var(--ink-2); font-size: var(--fs-12); font-variant-numeric: tabular-nums; }
.stop { color: var(--danger); }

@media (max-width: 1023px) {
  .chat { height: 100dvh; }
  .side-wrap {
    position: fixed;
    inset: 0 auto 0 0;
    z-index: 40;
    width: min(300px, 86vw);
    flex: none;
    transform: translateX(-100%);
    transition: transform 220ms cubic-bezier(0.16, 1, 0.3, 1);
    box-shadow: var(--e-3);
  }
  .chat.is-drawer-open .side-wrap { transform: none; }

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
  .chat.is-drawer-open .scrim { opacity: 1; pointer-events: auto; }

  .drawer-close {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    position: absolute;
    top: 10px;
    right: 10px;
    width: 40px;
    min-width: 40px;
    height: 40px;
    min-height: 40px;
    padding: 0;
  }
  .drawer-close svg { width: 18px; height: 18px; }

  .menu-toggle {
    display: inline-flex;
    width: 40px;
    min-width: 40px;
    height: 40px;
    min-height: 40px;
  }
}

@media (max-width: 767px) {
  .topbar { gap: var(--s-2); padding: 0 var(--s-4); }
  .user { display: none; }
  .banner,
  .notice { margin: var(--s-2) var(--s-4) 0; }
  .messages { padding: var(--s-4) var(--s-4) var(--s-1); }
  .welcome { margin-top: 10vh; }
  .welcome h2 { font-size: var(--fs-20); }
  .composer-wrap { padding: var(--s-2) var(--s-4) 0; padding-bottom: max(var(--s-3), env(safe-area-inset-bottom)); }
  .composer .composer-input { font-size: var(--fs-16); }
  .composer-bar { flex-wrap: wrap; row-gap: var(--s-2); }
  .composer-right { flex: 1 1 100%; flex-wrap: wrap; }
}

@media (prefers-reduced-motion: reduce) {
  .side-wrap,
  .scrim { transition: none; }
}
</style>
