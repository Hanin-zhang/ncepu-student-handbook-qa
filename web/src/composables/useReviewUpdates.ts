import { watch, type Ref } from 'vue'
import { request } from '@/api/client'
import type { MessageItem } from '@/api/types'
import type { UiMessage } from '@/components/chat/MessageItem.vue'

/** 只更新可见会话中仍在生成或审核的历史消息，不重载整页。 */
export function useReviewUpdates(session: Ref<string | null>, messages: Ref<UiMessage[]>,
                                 update: (rows: MessageItem[]) => void) {
  const pending = () => messages.value.filter(m => m.role === 'ASSISTANT' &&
    (m.status === 'REVIEWING' || m.status === 'PENDING')).map(m => m.id).join(',')

  watch([session, pending], ([id, keys], _, cleanup) => {
    if (!id || !keys) return
    const ids = keys.split(',')
    let delay = 5000
    let timer: number | undefined
    let stopped = false
    let running = false

    function schedule(ms: number) {
      window.clearTimeout(timer)
      if (!document.hidden && !stopped && !running) timer = window.setTimeout(refresh, ms)
    }
    async function refresh() {
      if (document.hidden || stopped || running) return
      running = true
      try {
        for (let i = 0; i < ids.length; i += 50) {
          const rows = await request<MessageItem[]>(`/api/sessions/${id}/answers`, {
            query: { ids: ids.slice(i, i + 50).join(',') }
          })
          if (stopped || session.value !== id) return
          const changed = rows.filter(row => messages.value.some(m => m.id === row.messageId && m.status !== row.status))
          if (changed.length) update(changed)
        }
      } catch {
        // 短暂断网时保留等待提示，在下一轮重试。
      } finally {
        running = false
        delay = Math.min(delay + 2500, 15000)
        schedule(delay)
      }
    }
    const visibility = () => schedule(0)
    document.addEventListener('visibilitychange', visibility)
    schedule(delay)
    cleanup(() => {
      stopped = true
      window.clearTimeout(timer)
      document.removeEventListener('visibilitychange', visibility)
    })
  })
}
