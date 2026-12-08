import { defineStore } from 'pinia'
import { ref } from 'vue'
import { request } from '@/api/client'
import type { ModelList } from '@/api/types'

/** R-25 模型清单：全局只拉一次（静态配置，接口不可用时退化为空列表）。 */
export const useModelStore = defineStore('models', () => {
  const list = ref<ModelList>({ defaultModel: null, models: [] })
  const loaded = ref(false)
  const loading = ref(false)

  async function ensure(): Promise<void> {
    if (loaded.value || loading.value) return
    loading.value = true
    try {
      list.value = await request<ModelList>('/api/chat/models')
      loaded.value = true
    } catch {
      list.value = { defaultModel: null, models: [] }
    } finally {
      loading.value = false
    }
  }

  function byId(id: string | null | undefined) {
    if (!id) return null
    return list.value.models.find((m) => m.id === id) ?? null
  }

  return { list, loaded, loading, ensure, byId }
})
