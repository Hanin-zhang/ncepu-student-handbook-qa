<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { useReviewUpdates } from '@/composables/useReviewUpdates'
import { useSessionWindow } from '@/composables/useSessionWindow'
import { commonQuestions, relatedQuestions } from '@/components/chat/questions'
import { useDailyQuota } from '@/composables/useDailyQuota'
import { useRouter } from 'vue-router'
import SessionSidebar from '@/components/chat/SessionSidebar.vue'
import MessageItem, { type UiMessage } from '@/components/chat/MessageItem.vue'
import ModelPicker from '@/components/chat/ModelPicker.vue'
import UserMenu from '@/components/UserMenu.vue'
import {
  createSession, deleteSession, getSessionMemory, listMessages, renameSession,
  updateSessionMemory, updateSessionModel
} from '@/api/chatApi'
import { streamChat, type SseEvent } from '@/api/chat'
import { ApiError, newTraceId } from '@/api/client'
import { useAuthStore } from '@/stores/auth'
import { useModelStore } from '@/stores/models'
import { ErrorCode, type MessageItem as ApiMessage } from '@/api/types'

const auth = useAuthStore()
const models = useModelStore()
const router = useRouter()

const MAX_LEN = 500
const { quota, exhausted, resetLabel, refreshQuota, applyQuota } = useDailyQuota()

const activeId = ref<string | null>(null)
const { sessions, loading: sessionsLoading, cursor, failed: loadFailed, load, remove, changed,
  upsert, togglePin, syncTitle, reconcile } = useSessionWindow(activeId, startNewChat)
/** 尚未创建会话时用户选中的模型；只作用于之后新建的会话，不触发建会话。 */
const pendingModel = ref<string | null>(null)
const messages = ref<UiMessage[]>([])
const draft = ref('')
const inputError = ref<string | null>(null)
const banner = ref<string | null>(null)
const streaming = ref(false)
const creatingSession = ref(false)
const conversationLoading = ref(false)
const memoryEnabled = ref(false)
const memoryLoaded = ref(true)
const memorySaving = ref(false)
let selectionRevision = 0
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
/** 会话级模型；没有会话时用待用模型，再退回清单里的默认模型。 */
const currentModel = computed(
  () => activeSession.value?.modelId ?? pendingModel.value ?? models.list.defaultModel ?? null
)
const conversationBusy = computed(() => streaming.value || creatingSession.value || memorySaving.value)
const canSend = computed(() => !exhausted.value && !conversationBusy.value
  && !conversationLoading.value && draft.value.trim().length > 0)

function toUi(m: ApiMessage): UiMessage {
  return {
    id: m.messageId,
    feedback: m.feedback,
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

useReviewUpdates(activeId, messages, (rows) => {
  const el = listRef.value
  const atBottom = el && el.scrollHeight - el.scrollTop - el.clientHeight < 48
  for (const row of rows) {
    const message = messages.value.find(m => m.id === row.messageId)
    if (message) Object.assign(message, toUi(row), { raw: row.content ?? '' })
  }
  if (atBottom) void scrollToBottom()
})

async function onPin(id: string) {
  try {
    await togglePin(id)
  } catch (e) {
    banner.value = e instanceof ApiError ? e.message : '置顶状态保存失败'
  }
}

const suggestions = computed(() => {
  const last = messages.value[messages.value.length - 1]
  if (streaming.value || last?.role !== 'ASSISTANT' || last.status !== 'OK' ||
    !last.content.trim() || (last.raw?.length ?? 0) > last.content.length) return []
  return relatedQuestions(messages.value.filter(m => m.role === 'USER').map(m => m.content))
})

function ask(text: string) {
  if (draft.value.trim() && draft.value.trim() !== text) {
    showNotice('请先发送或清空输入框中的草稿')
    return
  }
  draft.value = text
  void send()
}

async function selectSession(id: string) {
  if (conversationBusy.value) return
  const revision = ++selectionRevision
  activeId.value = id
  banner.value = null
  messages.value = []
  memoryEnabled.value = false
  memoryLoaded.value = false
  conversationLoading.value = true
  const [history, memory] = await Promise.allSettled([listMessages(id, 1, 100), getSessionMemory(id)])
  if (revision !== selectionRevision) return
  conversationLoading.value = false
  if (history.status === 'fulfilled') {
    messages.value = history.value.items.map(toUi)
    void scrollToBottom()
  } else {
    banner.value = history.reason instanceof ApiError ? history.reason.message : '消息加载失败'
  }
  if (memory.status === 'fulfilled') {
    memoryEnabled.value = memory.value.memoryEnabled
    memoryLoaded.value = true
  } else if (!banner.value) {
    banner.value = memory.reason instanceof ApiError ? memory.reason.message : '长期记忆状态加载失败'
  }
}

async function toggleMemory() {
  if (conversationBusy.value || !memoryLoaded.value) return
  const previous = memoryEnabled.value
  const enabled = !previous
  const id = activeId.value
  memoryEnabled.value = enabled
  memorySaving.value = true
  banner.value = null
  try {
    if (id) {
      const result = await updateSessionMemory(id, enabled)
      memoryEnabled.value = result.memoryEnabled
      if (activeSession.value) activeSession.value.memoryEnabled = result.memoryEnabled
    } else {
      const created = await createSession(undefined, currentModel.value, enabled)
      activeId.value = created.sessionId
      memoryEnabled.value = created.memoryEnabled
      upsert(created.session)
    }
  } catch (e) {
    memoryEnabled.value = previous
    banner.value = e instanceof ApiError ? e.message : '长期记忆保存失败，请重试'
  } finally {
    memorySaving.value = false
  }
}

/** R-26：手动改标题；本地先更新，失败再回滚。 */
async function onRenameSession(id: string, title: string) {
  const target = sessions.value.find((s) => s.sessionId === id)
  changed()
  const originalSource = target?.titleSource
  const previous = target?.title
  if (target) {
    target.title = title
    target.titleSource = 'USER'
  }
  try {
    const resp = await renameSession(id, title)
    if (target) target.title = resp.title
  } catch (e) {
    if (target && previous !== undefined) {
      target.title = previous
      target.titleSource = originalSource ?? null
    }
    banner.value = e instanceof ApiError ? e.message : '重命名失败'
  }
}

function startNewChat() {
  if (conversationBusy.value) return
  ++selectionRevision
  activeId.value = null
  pendingModel.value = null
  messages.value = []
  inputError.value = null
  banner.value = null
  memoryEnabled.value = false
  memoryLoaded.value = true
  conversationLoading.value = false
}

/** 移动端会话抽屉：纯视觉状态，不参与任何业务判断。 */
const drawerOpen = ref(false)
/** 桌面端侧栏收起成图标条：纯视觉状态。 */
const sideCollapsed = ref(false)
/** 收起/展开时边缘墨痕的阶段：只驱动一层装饰，不参与业务。 */
const inkPhase = ref<'idle' | 'in' | 'out'>('idle')
let inkTimer: number | undefined

/** 每次开合重新随机生成墨点、墨丝与墨渍，位置与时机都不重复。 */
interface InkSpeck { id: number; cx: number; cy: number; r: number; delay: number }
interface InkStreak { id: number; d: string; w: number; delay: number }
interface InkBlot { id: number; d: string; delay: number }
const inkSeed = ref(0)
const inkSpecks = ref<InkSpeck[]>([])
const inkStreaks = ref<InkStreak[]>([])
const inkBlots = ref<InkBlot[]>([])

function buildInk() {
  const rnd = Math.random
  const specks: InkSpeck[] = []
  for (let i = 0; i < 18; i++) {
    specks.push({
      id: i,
      cx: +(4 + rnd() * 78).toFixed(1),
      cy: +(rnd() * 900).toFixed(1),
      r: +(0.5 + rnd() * 1.9).toFixed(2),
      delay: Math.round(90 + rnd() * 280)
    })
  }
  const streaks: InkStreak[] = []
  for (let i = 0; i < 6; i++) {
    const x = 6 + rnd() * 60
    const y = rnd() * 860
    const len = 14 + rnd() * 34
    const bend = (rnd() - 0.5) * 10
    streaks.push({
      id: i,
      d: `M${x.toFixed(1)} ${y.toFixed(1)} q${bend.toFixed(1)} ${(len / 2).toFixed(1)} ${(bend * 0.4).toFixed(1)} ${len.toFixed(1)}`,
      w: +(0.6 + rnd() * 0.9).toFixed(2),
      delay: Math.round(110 + rnd() * 300)
    })
  }
  const blots: InkBlot[] = []
  for (let i = 0; i < 3; i++) {
    const x = 10 + rnd() * 54
    const y = 60 + rnd() * 780
    const r = 2.6 + rnd() * 3.4
    const pts: string[] = []
    for (let k = 0; k < 6; k++) {
      const a = (k / 6) * Math.PI * 2
      const rr = r * (0.72 + rnd() * 0.5)
      pts.push(`${(x + Math.cos(a) * rr).toFixed(1)} ${(y + Math.sin(a) * rr).toFixed(1)}`)
    }
    blots.push({ id: i, d: `M${pts[0]} L${pts.slice(1).join(' L')} Z`, delay: Math.round(140 + rnd() * 260) })
  }
  inkSpecks.value = specks
  inkStreaks.value = streaks
  inkBlots.value = blots
  inkSeed.value += 1
}

function openDrawer() {
  drawerOpen.value = true
  reconcile()
}
function closeDrawer() {
  drawerOpen.value = false
}
function toggleSide() {
  sideCollapsed.value = !sideCollapsed.value
  buildInk()
  inkPhase.value = sideCollapsed.value ? 'out' : 'in'
  window.clearTimeout(inkTimer)
  inkTimer = window.setTimeout(() => (inkPhase.value = 'idle'), 760)
}
function onSelectSession(id: string) {
  closeDrawer()
  selectSession(id)
}
function onNewChat() {
  closeDrawer()
  startNewChat()
}

let noticeTimer: number | undefined
function showNotice(text: string) {
  notice.value = text
  window.clearTimeout(noticeTimer)
  noticeTimer = window.setTimeout(() => (notice.value = null), 2200)
}

/**
 * 模型是会话级：切换模型与新建会话无关。
 * - 已有会话：只更新当前会话的模型，不新建、不删除任何会话；
 * - 尚未提问（没有会话）：仅记住待用模型，首次发送时才随新会话一起提交。
 */
async function onModelSelect(id: string) {
  if (conversationBusy.value) return
  changed()
  const session = activeSession.value
  if (!session) {
    pendingModel.value = id
    showNotice('已切换模型')
    return
  }
  if (session.modelId === id) return
  const previous = session.modelId
  session.modelId = id
  banner.value = null
  try {
    const resp = await updateSessionModel(session.sessionId, id)
    session.modelId = resp.modelId
    showNotice('已切换模型')
  } catch (e) {
    session.modelId = previous
    banner.value = e instanceof ApiError ? e.message : '切换模型失败'
  }
}

async function onRemoveSession(id: string) {
  if (conversationBusy.value) return
  try {
    await deleteSession(id)
    if (activeId.value === id) {
      startNewChat()
    }
    remove(id)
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
    case 'review_pending':
      placeholder.id = ev.data.messageId
      placeholder.status = 'REVIEWING'
      placeholder.raw = placeholder.content = ''
      placeholder.citations = []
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
  const originalDraft = draft.value
  const question = originalDraft.trim()
  if (!canSend.value) return
  if ([...question].length > MAX_LEN) {
    inputError.value = `问题超过 ${MAX_LEN} 字，请缩短`
    return
  }
  inputError.value = null
  banner.value = null

  let sessionId = activeId.value
  try {
    if (!sessionId) {
      creatingSession.value = true
      const created = await createSession(null, currentModel.value)
      sessionId = created.sessionId
      activeId.value = sessionId
      upsert(created.session)
      memoryEnabled.value = created.memoryEnabled
    }
  } catch (e) {
    banner.value = e instanceof ApiError ? e.message : '创建会话失败'
    return
  } finally {
    creatingSession.value = false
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
  streaming.value = true
  thinkingSeconds.value = 0
  window.clearInterval(thinkingTimer)
  thinkingTimer = window.setInterval(() => {
    if (placeholder.content) return
    thinkingSeconds.value += 1
  }, 1000)
  await scrollToBottom()

  let started = false
  let failed = false
  controller = new AbortController()
  try {
    await streamChat(sessionId, question, newTraceId(), controller.signal, {
      onEvent: (ev) => {
        if (ev.event === 'started') {
          if (draft.value === originalDraft) draft.value = ''
          started = true
          if (ev.data.quota) applyQuota(ev.data.quota)
          else void refreshQuota()
          const current = activeSession.value
          if (current) upsert({ ...current, updatedAt: new Date().toISOString() })
        }
        if (ev.event === 'error') failed = true
        handleEvent(ev, live)
      },
      onPrepareError: (err, snapshot) => {
        if (err.code === ErrorCode.DAILY_QUOTA_EXHAUSTED) {
          // 服务器没有创建这轮消息，移除两个临时气泡，保留输入框里的草稿。
          messages.value.splice(-2)
          if (snapshot) applyQuota(snapshot)
          else banner.value = err.message
          return
        }
        live.status = 'ERROR'
        live.errorCode = String(err.code)
        live.errorMessage = err.message
      }
    })
  } catch (e) {
    failed = true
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
    if (failed) void refreshQuota()
    if (started) syncTitle(sessionId, question)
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
  const initial = selectionRevision
  await load()
  if (initial === selectionRevision && !activeId.value && sessions.value.length)
    await selectSession(sessions.value[0].sessionId)
})
</script>

<template>
  <div
    class="chat app-surface"
    :class="{
      'is-drawer-open': drawerOpen,
      'is-side-collapsed': sideCollapsed,
      'ink-in': inkPhase === 'in',
      'ink-out': inkPhase === 'out'
    }"
  >
    <!-- 水墨滤镜：给分隔线与墨痕做不规则毛边和宣纸纤维感 -->
    <svg class="ink-defs" width="0" height="0" aria-hidden="true" focusable="false">
      <filter id="ink-rough" x="-30%" y="-5%" width="160%" height="110%">
        <feTurbulence type="fractalNoise" baseFrequency="0.85 0.035" numOctaves="2" seed="11" result="fiber" />
        <feDisplacementMap in="SourceGraphic" in2="fiber" scale="5" xChannelSelector="R" yChannelSelector="G" />
      </filter>
    </svg>

    <div class="scrim" aria-hidden="true" @click="closeDrawer" />

    <div class="side-wrap">
      <SessionSidebar
        :sessions="sessions"
        :active-id="activeId"
        :loading="sessionsLoading"
        :has-more="!!cursor"
        :failed="loadFailed"
        @more="load(!!cursor)"
        @pin="onPin"
        :collapsed="sideCollapsed"
        @select="onSelectSession"
        @create="onNewChat"
        @remove="onRemoveSession"
        @rename="onRenameSession"
        @toggle-collapse="toggleSide"
      />
      <span class="ink-trail" aria-hidden="true">
        <svg v-if="inkPhase !== 'idle'" :key="inkSeed" class="ink-svg" viewBox="0 0 120 900" preserveAspectRatio="none">
          <g class="ink-body" filter="url(#ink-rough)">
            <path class="wash" d="M2 0 C14 150 4 300 12 450 S6 700 10 900 L34 900 C26 700 38 450 28 300 S36 150 30 0 Z" />
            <path class="stroke" d="M6 0 C16 150 8 300 14 450 S10 700 12 900 L22 900 C18 700 26 450 20 300 S26 150 20 0 Z" />
            <path class="dry" d="M13 0 C21 150 13 300 19 450 S15 700 17 900" />
          </g>
          <g class="ink-specks">
            <circle v-for="s in inkSpecks" :key="`c${s.id}`" :cx="s.cx" :cy="s.cy" :r="s.r" :style="{ animationDelay: `${s.delay}ms` }" />
            <path v-for="s in inkStreaks" :key="`s${s.id}`" class="streak" :d="s.d" :stroke-width="s.w" :style="{ animationDelay: `${s.delay}ms` }" />
            <path v-for="b in inkBlots" :key="`b${b.id}`" class="blot" :d="b.d" :style="{ animationDelay: `${b.delay}ms` }" />
          </g>
        </svg>
      </span>
      <button class="drawer-close" aria-label="关闭会话列表" @click="closeDrawer">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
          <path d="M6 6l12 12M18 6L6 18" />
        </svg>
      </button>
      <div class="side-foot">
        <UserMenu
          :name="auth.user?.displayName || auth.user?.username || '未登录'"
          :is-admin="auth.canReview"
          :compact="sideCollapsed"
          @admin="router.push(auth.isAdmin ? '/admin/documents' : '/admin/reviews')"
          @logout="auth.logout().then(() => router.replace('/login'))"
        />
      </div>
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
      </header>

      <div v-if="banner" class="banner">{{ banner }}</div>
      <div v-if="notice" class="notice">{{ notice }}</div>

      <div ref="listRef" class="messages">
        <div v-if="!messages.length" class="welcome">
          <img class="welcome-logo" src="/logo-mark.png" width="460" height="460" alt="" />
          <h2 class="welcome-title">
            <img src="/title-calligraphy.png" width="1355" height="194" alt="你好，我是学生手册助手" />
          </h2>
          <p class="welcome-note">可以咨询学生手册相关问题，小电随时为您服务~</p>
          <RouterLink to="/handbook" target="_blank" rel="noopener" class="browse">浏览手册速查 ↗</RouterLink>
          <div v-if="!conversationLoading" class="questions" aria-label="常见问题">
            <button v-for="q in commonQuestions" :key="q" :disabled="exhausted || conversationBusy" @click="ask(q)">
              {{ q }} <span aria-hidden="true">↗</span>
            </button>
          </div>
        </div>
        <div class="thread" data-reveal>
          <MessageItem
            v-for="m in messages"
            :key="m.id"
            :message="m"
            @feedback="m.feedback = $event"
            :thinking-seconds="thinkingSeconds"
            :typing="m.role === 'ASSISTANT' && ((m.raw?.length ?? 0) > m.content.length || m.status === 'STREAMING'
              || (streaming && m === messages.at(-1) && m.status === 'OK'))"
          />
          <div v-if="suggestions.length" class="questions follow-ups">
            <p>你可能还想问</p>
            <button v-for="q in suggestions" :key="q" :disabled="exhausted || conversationBusy" @click="ask(q)">
              {{ q }} <span aria-hidden="true">↗</span>
            </button>
          </div>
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
            <div class="composer-left">
              <span v-if="inputError" class="input-error" role="alert">{{ inputError }}</span>
              <span class="count">{{ [...draft].length }}/{{ MAX_LEN }}</span>
              <button
                class="memory-chip"
                type="button"
                role="switch"
                :aria-checked="memoryEnabled"
                :aria-busy="memorySaving"
                :disabled="conversationBusy || !memoryLoaded"
                title="允许当前会话保存和使用你明确提出的回答偏好"
                @click="toggleMemory"
              >
                <svg class="memory-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                  <path d="M9 18h6" />
                  <path d="M10 21h4" />
                  <path d="M12 3a6 6 0 0 0-3.6 10.8c.6.5.9 1.2.9 2v.2h5.4V16c0-.8.3-1.5.9-2A6 6 0 0 0 12 3z" />
                </svg>
                <span>长期记忆</span>
              </button>
              <span v-if="quota?.enabled" class="quota" :class="{ low: quota.remainingCount <= 3 }" role="status">
                <template v-if="exhausted">
                  今日次数已用完，{{ resetLabel }}恢复
                  <button type="button" class="quota-refresh" @click="refreshQuota">刷新</button>
                </template>
                <template v-else>今日还可提问 {{ quota.remainingCount }} / {{ quota.dailyLimit }} 次</template>
              </span>
            </div>
            <div class="composer-right">
              <ModelPicker
                :models="models.list.models"
                :current="currentModel"
                :disabled="conversationBusy"
                @select="onModelSelect"
              />
              <button v-if="streaming" class="icon-btn stop" aria-label="停止生成" title="停止生成" @click="stop">
                <svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                  <rect x="7" y="7" width="10" height="10" rx="1.5" />
                </svg>
              </button>
              <button v-else class="icon-btn send" aria-label="发送" title="发送" :disabled="!canSend" @click="send">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                  <path d="M12 19V6" />
                  <path d="M6 12l6-6 6 6" />
                </svg>
              </button>
            </div>
          </div>
        </div>
      </div>
    </section>
  </div>
</template>

<style scoped>
.chat { --paper: #fdfcf8; --surface: #ffffff; --rule: #d8ded6; --ink-2: #56675f; --moss: #155944; --ink: #16362c; --r-1: 8px; --r-2: 14px; display: flex; height: 100%; overflow: hidden; background: var(--paper); }
.ink-defs { position: absolute; width: 0; height: 0; pointer-events: none; }

/* 会话侧栏：桌面常驻（可收成图标条），窄屏抽屉。整体比主区低一档 */
.side-wrap {
  position: relative;
  flex: 0 0 264px;
  width: 264px;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: #f2f5ee;
  transition: flex-basis 250ms ease-out, width 250ms ease-out;
}
.chat.is-side-collapsed .side-wrap { flex-basis: 56px; width: 56px; }

/* 右边缘水墨分隔线：1px 清晰墨线 + 两侧渗墨晕染，hover 稍加深 */
.side-wrap::before {
  content: '';
  position: absolute;
  top: 0;
  bottom: 0;
  right: -9px;
  width: 18px;
  pointer-events: none;
  opacity: 0.8;
  background: linear-gradient(
    90deg,
    transparent 0%,
    color-mix(in srgb, var(--moss) 7%, transparent) 30%,
    color-mix(in srgb, var(--moss) 16%, transparent) 48%,
    color-mix(in srgb, var(--moss) 7%, transparent) 70%,
    transparent 100%
  );
  filter: url(#ink-rough);
  transition: opacity 200ms ease;
}
.side-wrap::after {
  content: '';
  position: absolute;
  top: 0;
  bottom: 0;
  right: 0;
  width: 1px;
  pointer-events: none;
  opacity: 0.8;
  background: color-mix(in srgb, var(--moss) 26%, transparent);
  /* 飞白：笔锋略干的几处轻微断墨 */
  mask-image: repeating-linear-gradient(
    180deg,
    #000 0 26px,
    rgba(0, 0, 0, 0.55) 26px 29px,
    #000 29px 58px,
    rgba(0, 0, 0, 0.72) 58px 61px,
    #000 61px 97px
  );
  transition: opacity 200ms ease;
}
.side-wrap:hover::before,
.side-wrap:hover::after { opacity: 1; }

/* 墨痕残影：只贴在侧栏边缘外侧，不压文字、不拦点击 */
.ink-trail {
  position: absolute;
  top: 0;
  bottom: 0;
  left: 100%;
  width: 132px;
  pointer-events: none;
  opacity: 0;
  transform-origin: left center;
}
.ink-svg { display: block; width: 100%; height: 100%; overflow: visible; }
/* 浓淡三层：淡墨铺底、浓墨主干、飞白细线 */
.ink-body .wash { fill: #1c1b18; opacity: 0.06; }
.ink-body .stroke { fill: #1c1b18; opacity: 0.12; }
.ink-body .dry {
  fill: none;
  stroke: #1c1b18;
  stroke-width: 1.2;
  stroke-linecap: round;
  stroke-dasharray: 26 18 44 12 60 22;
  opacity: 0.11;
}
.ink-specks circle,
.ink-specks .blot { fill: #1c1b18; opacity: 0; }
.ink-specks .streak { fill: none; stroke: #1c1b18; stroke-linecap: round; opacity: 0; }

.chat.ink-in .ink-trail { animation: ink-in 460ms 90ms cubic-bezier(0.16, 1, 0.3, 1) both; }
.chat.ink-out .ink-trail { animation: ink-out 460ms 90ms cubic-bezier(0.16, 1, 0.3, 1) both; }
.chat.ink-in .ink-specks > * { animation: speck-in 400ms ease-out both; }
.chat.ink-out .ink-specks > * { animation: speck-out 400ms ease-out both; }
/* 展开：笔痕顺着边缘从左向右扫开 */
@keyframes ink-in {
  0% { opacity: 0; transform: translateX(-30px) scaleX(0.4); }
  30% { opacity: 1; }
  100% { opacity: 0; transform: translateX(14px) scaleX(1.15); }
}
/* 收起：沿原路径回流、淡出 */
@keyframes ink-out {
  0% { opacity: 0; transform: translateX(20px) scaleX(1.15); }
  30% { opacity: 1; }
  100% { opacity: 0; transform: translateX(-28px) scaleX(0.4); }
}
@keyframes speck-in {
  0% { opacity: 0; transform: translate(-12px, 8px); }
  45% { opacity: 0.9; }
  100% { opacity: 0; transform: translate(6px, -6px); }
}
@keyframes speck-out {
  0% { opacity: 0; transform: translate(12px, -8px); }
  45% { opacity: 0.9; }
  100% { opacity: 0; transform: translate(-8px, 6px); }
}

.side-wrap :deep(.side) { flex: 1; min-height: 0; }
.side-foot {
  flex: 0 0 auto;
  padding: var(--s-2);
  border-top: 1px solid color-mix(in srgb, var(--rule) 55%, transparent);
}
.chat.is-side-collapsed .side-foot { padding: var(--s-2) 0; }
.drawer-close { display: none; }
.scrim { display: none; }

.main { flex: 1; min-width: 0; display: flex; flex-direction: column; }

/* 会话信息与记忆开关 */
.topbar {
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  gap: var(--s-2);
  height: 64px;
  padding: 0 var(--s-6);
  border-bottom: 1px solid #e7ebe4;
}
.menu-toggle { display: none; align-items: center; justify-content: center; padding: 0; }
.menu-toggle svg { width: 20px; height: 20px; }
.topbar-title {
  flex: 1;
  min-width: 0;
  font-size: var(--fs-15);
  font-weight: 600;
  color: var(--ink);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

/* 长期记忆：输入框左下角的胶囊开关，选中态使用项目主色（墨绿） */
.memory-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  flex: none;
  min-height: 24px;
  padding: 2px 10px 2px 8px;
  border: 1px solid #d4ded4;
  border-radius: 999px;
  background: var(--surface);
  color: #4f5d55;
  font-size: var(--fs-12);
  line-height: 1.4;
  white-space: nowrap;
  transition: border-color 160ms ease, background 160ms ease, color 160ms ease;
}
.memory-chip:hover:not(:disabled) {
  border-color: color-mix(in srgb, var(--moss) 45%, #d4ded4);
  background: color-mix(in srgb, var(--moss) 5%, var(--surface));
  color: var(--moss);
}
.memory-chip:disabled { opacity: .5; cursor: default; }
.memory-chip[aria-checked='true'] {
  border-color: color-mix(in srgb, var(--moss) 62%, transparent);
  background: color-mix(in srgb, var(--moss) 11%, var(--surface));
  color: var(--moss);
  font-weight: 600;
}
.memory-chip[aria-checked='true']:hover:not(:disabled) {
  background: color-mix(in srgb, var(--moss) 16%, var(--surface));
  border-color: color-mix(in srgb, var(--moss) 72%, transparent);
}
.memory-icon { width: 13px; height: 13px; flex: 0 0 13px; }

.banner,
.notice {
  flex: 0 0 auto;
  margin: 0 var(--s-6);
  padding: var(--s-2) var(--s-3);
  border: 1px solid;
  border-radius: var(--r-1);
  font-size: var(--fs-13);
}
.banner { border-color: color-mix(in srgb, var(--danger) 32%, var(--rule)); background: var(--danger-soft); color: var(--danger); }
.notice { border-color: color-mix(in srgb, var(--moss) 26%, var(--rule)); background: var(--brand-soft); color: var(--moss); }

/* 消息区：主内容周围留更多空气 */
.messages { flex: 1; min-height: 0; overflow-y: auto; padding: var(--s-6) var(--s-6) var(--s-4); }
.thread { width: 100%; max-width: 760px; margin: 0 auto; }

.welcome {
  min-height: 100%;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: clamp(10px, 2vh, 20px);
}
.welcome-logo {
  width: clamp(84px, min(32vw, 19vh), 164px);
  height: auto;
  /* 图标右侧留白较宽，按图案中心对齐题字。 */
  transform: translateX(6%);
}
.welcome-title { width: min(94%, 520px); margin: 0; }
.welcome-title img { display: block; width: 100%; height: auto; }
.welcome-note {
  margin: 0;
  color: var(--ink-2);
  font-size: var(--fs-13);
  line-height: 1.5;
  text-align: center;
  text-wrap: balance;
}
.browse { padding: var(--s-2); color: var(--moss); }
.browse:hover { text-decoration: underline; }
.questions { width: min(100%, 360px); }
.questions button {
  width: 100%;
  min-height: 42px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  text-align: left;
  font-size: 14px;
  color: var(--ink-2);
  padding: 7px 12px;
  background: transparent;
  border: 0;
  border-radius: 0;
  box-shadow: none;
  border-top: 1px solid color-mix(in srgb, var(--moss) 14%, transparent);
  transition: background .18s, color .18s;
}
.questions button span { color: var(--moss); opacity: .68; }
.questions button:hover:not(:disabled), .questions button:focus-visible {
  background: color-mix(in srgb, var(--moss) 6%, transparent);
  color: var(--moss);
}
.questions button:disabled { opacity: .55; }
.follow-ups { margin: 16px 0 12px; }
.follow-ups p { font-size: 13px; color: var(--moss); margin: 0 0 8px 12px; }
@media (max-height: 700px) {
  .welcome { gap: 6px; }
  .welcome-logo { width: 70px; }
  .welcome-title { width: min(94%, 350px); }
  .questions button { min-height: 36px; padding-block: 5px; }
}

/* 输入区 */
.composer-wrap { flex: 0 0 auto; padding: var(--s-2) var(--s-6) var(--s-6); }
.composer {
  max-width: 760px;
  margin: 0 auto;
  padding: var(--s-3) var(--s-3) var(--s-2);
  background: var(--surface);
  border: 1px solid #d4ded4;
  border-radius: 20px;
  box-shadow: 0 6px 25px #183b2c0c;
}
.composer:hover { border-color: #92ab9e; }
.composer:focus-within {
  background: var(--surface);
  border-color: var(--moss);
  box-shadow: 0 0 0 3px #1559440d, 0 6px 30px #16392a0d;
}
.composer .composer-input {
  display: block;
  width: 100%;
  min-height: 68px;
  max-height: 220px;
  padding: 0 var(--s-1);
  border: 0;
  background: transparent;
  box-shadow: none;
  font-size: var(--fs-15);
  line-height: 1.75;
  resize: none;
}
.composer .composer-input:focus { border: 0; box-shadow: none; }
.composer-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--s-3);
  margin-top: var(--s-2);
}
.composer-left { display: flex; align-items: center; flex-wrap: wrap; gap: var(--s-1) var(--s-3); min-width: 0; }
.quota { color: var(--ink-2); font-size: var(--fs-12); font-variant-numeric: tabular-nums; }
.quota.low { color: var(--danger); }
.quota-refresh { border: 0; background: transparent; color: var(--moss); cursor: pointer; text-decoration: underline; }
.composer-right { display: flex; align-items: center; justify-content: flex-end; gap: var(--s-2); min-width: 0; }
.input-error { color: var(--danger); font-size: var(--fs-12); }
.count { color: color-mix(in srgb, var(--ink-2) 80%, var(--paper)); font-size: var(--fs-12); font-variant-numeric: tabular-nums; }

/* 发送/停止：和输入区融合的小图标按钮，可发送时才用主色 */
.icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  min-width: 32px;
  height: 32px;
  min-height: 32px;
  padding: 0;
  border-color: transparent;
  border-radius: var(--r-2);
  background: color-mix(in srgb, var(--ink) 7%, var(--surface));
  color: var(--ink-2);
}
.composer .icon-btn { border-radius: 50%; width: 38px; height: 38px; }
.icon-btn svg { width: 20px; height: 20px; }
.icon-btn:hover:not(:disabled) {
  background: color-mix(in srgb, var(--ink) 10%, var(--surface));
  border-color: transparent;
  color: var(--ink);
}
.icon-btn.send:not(:disabled) { background: var(--moss); color: #fff; }
.icon-btn.send:not(:disabled):hover { background: color-mix(in srgb, var(--moss) 86%, #000); color: #fff; }
.icon-btn.stop { color: var(--danger); background: var(--danger-soft); }

@media (max-width: 1023px) {
  .chat { height: 100dvh; }
  .side-wrap,
  .chat.is-side-collapsed .side-wrap {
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
  .ink-trail { display: none; }
  /* 抽屉里给关闭按钮让位 */
  .side-wrap :deep(.head) { padding-right: 44px; }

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
    top: 8px;
    right: 8px;
    width: 36px;
    min-width: 36px;
    height: 36px;
    min-height: 36px;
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
  .topbar { height: 56px; padding: 0 var(--s-3); }
  .banner,
  .notice { margin: 0 var(--s-4); }
  .messages { padding: var(--s-4) var(--s-4) var(--s-2); }
  .composer-wrap { padding: var(--s-2) var(--s-3) 0; padding-bottom: max(var(--s-3), env(safe-area-inset-bottom)); }
  .composer { padding: var(--s-2); }
  .composer .composer-input { font-size: var(--fs-16); }
  .composer-right :deep(.label) { max-width: 32vw; }
  .composer-bar { flex-wrap: wrap; row-gap: var(--s-2); }
  .composer-left { flex: 1 1 auto; }
  .composer-right { flex: 0 0 auto; }
  .composer .icon-btn { width: 44px; min-width: 44px; height: 44px; min-height: 44px; }
}

@media (max-height: 620px) {
  .messages:has(.welcome) { padding-block: 4px; }
  .welcome { gap: 3px; }
  .welcome-logo { width: 48px; }
  .welcome-note { font-size: var(--fs-12); }
  .browse { padding: 3px 8px; }
}

@media (max-height: 520px) and (min-width: 560px) {
  .welcome:has(.questions) {
    display: grid;
    grid-template-columns: minmax(0, 320px) minmax(0, 310px);
    grid-template-rows: repeat(4, auto);
    align-content: center;
    justify-items: center;
    column-gap: 4vw;
  }
  .welcome .questions { grid-column: 2; grid-row: 1 / -1; }
  .welcome .questions button { min-height: 31px; padding-block: 3px; }
}

@media (max-height: 520px) {
  .messages:has(.welcome) { padding-block: 4px; }
  .welcome { gap: 2px; }
  .welcome-logo { width: clamp(36px, 13vh, 64px); }
  .welcome-title { width: min(90%, 74vh, 320px); }
  .browse { padding: 3px 8px; font-size: var(--fs-14); }
}

@media (prefers-reduced-motion: reduce) {
  .side-wrap,
  .scrim { transition: none; }
}
</style>
