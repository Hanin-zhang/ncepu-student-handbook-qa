import { ref } from 'vue'
import { ApiError } from '@/api/client'

/** 列表页通用状态：页码、加载、错误、数据。 */
export function usePaged<T>() {
  const items = ref<T[]>([])
  const total = ref(0)
  const page = ref(1)
  const size = ref(20)
  const loading = ref(false)
  const error = ref<string | null>(null)

  async function run(loader: () => Promise<{ items: T[]; total: number }>) {
    loading.value = true
    error.value = null
    try {
      const res = await loader()
      items.value = res.items
      total.value = res.total
    } catch (e) {
      error.value = e instanceof ApiError ? e.message : '加载失败'
      items.value = []
      total.value = 0
    } finally {
      loading.value = false
    }
  }

  function resetPage() {
    page.value = 1
  }

  return { items, total, page, size, loading, error, run, resetPage }
}
