import { ref } from 'vue'
import { ApiError } from '@/api/client'

const SIZE_KEY = 'campus_rag_page_size'
const SIZE_OPTIONS = [10, 20, 50, 100]

function loadSize(): number {
  try {
    const v = Number(localStorage.getItem(SIZE_KEY))
    if (SIZE_OPTIONS.includes(v)) return v
  } catch {
    /* 隐私模式等场景下读不到就用默认值 */
  }
  return 20
}

/** 列表页通用状态：页码、每页条数、加载、错误、数据。 */
export function usePaged<T>() {
  const items = ref<T[]>([])
  const total = ref(0)
  const page = ref(1)
  const size = ref(loadSize())
  const loading = ref(false)
  const error = ref<string | null>(null)
  let revision = 0

  async function run(loader: () => Promise<{ items: T[]; total: number }>) {
    // 状态刷新和手动翻页可能重叠，旧请求不得覆盖新页面。
    const current = ++revision
    loading.value = true
    error.value = null
    try {
      const res = await loader()
      if (current !== revision) return
      items.value = res.items
      total.value = res.total
    } catch (e) {
      if (current !== revision) return
      error.value = e instanceof ApiError ? e.message : '加载失败'
      items.value = []
      total.value = 0
    } finally {
      if (current === revision) loading.value = false
    }
  }

  function resetPage() {
    page.value = 1
  }

  /** 改每页条数：回到第一页，并把选择记到本地，下次进任何列表页沿用。 */
  function setSize(next: number) {
    if (!SIZE_OPTIONS.includes(next) || next === size.value) return
    size.value = next
    page.value = 1
    try {
      localStorage.setItem(SIZE_KEY, String(next))
    } catch {
      /* 存不了就算了，不影响本次使用 */
    }
  }

  return { items, total, page, size, loading, error, run, resetPage, setSize }
}
