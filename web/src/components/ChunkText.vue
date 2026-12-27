<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ApiError, request } from '@/api/client'

const props = defineProps<{ docId: string; index: number; review?: string }>()
const text = ref('')
const error = ref('')

async function readChunk() {
  error.value = ''
  try {
    text.value = await request<string>(`/api/admin/documents/${encodeURIComponent(props.docId)}/chunks/${props.index}`, {
      query: { review: props.review }
    })
    if (!text.value) throw new Error()
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : '正文加载失败'
  }
}
onMounted(readChunk)
</script>

<template>
  <div class="chunk-text" aria-live="polite">
    <div v-if="error" role="alert">{{ error }} <button @click="readChunk">重试</button></div>
    <div v-else-if="text">{{ text }}</div>
    <span v-else>正在读取正文…</span>
  </div>
</template>

<style scoped>
.chunk-text {
  padding: 14px; margin: 10px 0 14px; background: #edf3ec; border-radius: var(--r-2);
  line-height: 1.8; white-space: pre-wrap; overflow-wrap: anywhere; max-height: 44vh; overflow: auto;
}
</style>
