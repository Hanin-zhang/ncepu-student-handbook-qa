import { computed, onMounted, onUnmounted, ref } from 'vue'
import { getDailyQuota } from '@/api/chatApi'
import type { DailyQuota } from '@/api/types'

export function useDailyQuota() {
  const quota = ref<DailyQuota | null>(null)
  const exhausted = computed(() => quota.value?.enabled && quota.value.remainingCount === 0)
  const resetLabel = computed(() => {
    const reset = quota.value?.resetAt
    return reset ? new Date(reset).toLocaleString('zh-CN', {
      month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit', hour12: false
    }) : '次日'
  })
  let revision = 0
  let timer: number | undefined
  let disposed = false

  function applyQuota(value: DailyQuota) {
    if (disposed) return
    // 429 自带最新快照。忽略先发出、较晚返回的查询。
    revision++
    quota.value = value
    window.clearTimeout(timer)
    if (value.enabled && value.resetAt) {
      const delay = Date.parse(value.resetAt) - Date.now()
      // 本机时间不准时避免循环快速查询。
      timer = window.setTimeout(refreshQuota, delay > 0 ? delay + 250 : 60_000)
    }
  }

  async function refreshQuota() {
    if (disposed) return
    const requestId = ++revision
    try {
      const value = await getDailyQuota()
      if (requestId === revision) applyQuota(value)
    } catch {
      // 查询失败不能用过期的零余额一直阻止发送，最终仍由 POST 判断。
      if (requestId !== revision || disposed) return
      if (quota.value?.resetAt && Date.parse(quota.value.resetAt) <= Date.now()) quota.value = null
      window.clearTimeout(timer)
      timer = window.setTimeout(refreshQuota, 60_000)
    }
  }

  onMounted(() => {
    void refreshQuota()
    window.addEventListener('focus', refreshQuota)
  })
  onUnmounted(() => {
    disposed = true
    window.clearTimeout(timer)
    window.removeEventListener('focus', refreshQuota)
  })

  return { quota, exhausted, resetLabel, refreshQuota, applyQuota }
}
