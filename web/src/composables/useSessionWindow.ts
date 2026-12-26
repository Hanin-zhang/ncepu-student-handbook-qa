import { onMounted, onBeforeUnmount, ref, type Ref } from 'vue'
import { fetchWindow, pinSession, sessionSummary } from '@/api/chatApi'
import { ApiError } from '@/api/client'
import type { SessionItem } from '@/api/types'

function order(a: SessionItem, b: SessionItem) {
  if (!!a.pinnedAt !== !!b.pinnedAt) return a.pinnedAt ? -1 : 1
  const time = Date.parse(b.pinnedAt || b.updatedAt) - Date.parse(a.pinnedAt || a.updatedAt)
  return time || b.sessionId.length - a.sessionId.length || b.sessionId.localeCompare(a.sessionId)
}

export function useSessionWindow(activeId: Ref<string | null>, onMissing: () => void) {
  const sessions = ref<SessionItem[]>([])
  const loading = ref(false)
  const failed = ref(false)
  const cursor = ref<string | null>(null)
  const pinning = new Set<string>()
  let revision = 0
  let disposed = false
  let synced = 0
  let refreshPending = false
  const timers = new Map<string, number>()

  function changed() {
    // 废弃已在路上的旧页，避免复活已删除的项或覆盖新标题。
    revision++
    loading.value = false
  }

  function upsert(item: SessionItem) {
    changed()
    const old = sessions.value.find(s => s.sessionId === item.sessionId)
    if (old) Object.assign(old, item)
    else sessions.value.push(item)
    sessions.value.sort(order)
  }

  function remove(id: string) {
    changed()
    window.clearTimeout(timers.get(id))
    timers.delete(id)
    sessions.value = sessions.value.filter(s => s.sessionId !== id)
  }

  async function load(append = false) {
    if (disposed || loading.value || (append && !cursor.value)) return
    refreshPending = false
    const request = ++revision
    loading.value = true
    failed.value = false
    try {
      // 焦点恢复时重新核对已加载范围，包含其他客户端的删除和排序变动。
      const target = append ? 20 : Math.max(40, sessions.value.length)
      let after = append ? cursor.value : null
      const rows = new Map<string, SessionItem>()
      if (append) sessions.value.forEach(s => rows.set(s.sessionId, s))
      do {
        const size = append ? 20 : Math.min(100, target - rows.size)
        const page = await fetchWindow(after || undefined, size)
        if (request !== revision) return
        for (const item of [...page.pinnedItems, ...page.items]) rows.set(item.sessionId, item)
        after = page.nextCursor
      } while (!append && after && rows.size < target)
      const selected = activeId.value
      if (!append && selected && !rows.has(selected)) {
        try {
          rows.set(selected, await sessionSummary(selected))
        } catch (e) {
          if (!(e instanceof ApiError && e.status === 404)) throw e
          if (request === revision && selected === activeId.value) onMissing()
        }
      }
      if (request !== revision) return
      sessions.value = [...rows.values()].sort(order)
      cursor.value = after
      if (!append) synced = Date.now()
    } catch {
      if (request === revision) failed.value = true
    } finally {
      if (request === revision) {
        loading.value = false
        if (refreshPending) reconcile()
      }
    }
  }

  async function togglePin(id: string) {
    const row = sessions.value.find(s => s.sessionId === id)
    if (!row || pinning.has(id)) return
    pinning.add(id)
    const previous = row.pinnedAt
    const pin = !previous
    upsert({ ...row, pinnedAt: pin ? new Date().toISOString() : null })
    try {
      const saved = await pinSession(id, pin)
      if (sessions.value.includes(row)) upsert({ ...row, pinnedAt: saved.pinnedAt })
    } catch (e) {
      if (sessions.value.includes(row)) upsert({ ...row, pinnedAt: previous })
      throw e
    } finally {
      pinning.delete(id)
      if (refreshPending) reconcile()
    }
  }

  function syncTitle(id: string, question: string, attempt = 0) {
    const row = sessions.value.find(s => s.sessionId === id)
    const provisional = [...question.trim()].slice(0, 50).join('')
    if (disposed || !row || row.titleSource === 'USER' || timers.has(id)) return
    if (row.title !== '新会话' && row.title !== provisional) return
    const delay = [300, 1600, 4500, 6500][attempt]
    if (!delay) return
    timers.set(id, window.setTimeout(async () => {
      timers.delete(id)
      if (row.titleSource === 'USER') return
      try {
        const saved = await sessionSummary(id)
        const current = sessions.value.find(s => s.sessionId === id)
        if (current && current.titleSource !== 'USER') current.title = saved.title
      } catch { /* 下次聚焦时仍会同步 */ }
      syncTitle(id, question, attempt + 1)
    }, delay))
  }

  function reconcile() {
    if (Date.now() - synced < 3000 || disposed) return
    if (loading.value || pinning.size) refreshPending = true
    else void load()
  }

  onMounted(() => window.addEventListener('focus', reconcile))
  onBeforeUnmount(() => {
    disposed = true
    changed()
    timers.forEach(t => window.clearTimeout(t))
    window.removeEventListener('focus', reconcile)
  })
  return { sessions, loading, failed, cursor, load, upsert, changed, remove, togglePin, syncTitle, reconcile }
}
