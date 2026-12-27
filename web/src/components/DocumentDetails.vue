<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ApiError, request } from '@/api/client'
import type { DocumentDetail } from '@/api/types'
import { webSource } from '@/api/webPolicy'
import { formatBytes } from '@/utils/format'

const props = defineProps<{ docId: string; labels: Record<string, string> }>()
const emit = defineEmits<{ close: [] }>()
const url = '/api/admin/documents/' + encodeURIComponent(props.docId)
const dialog = ref<HTMLDialogElement>()
const detail = ref<DocumentDetail>()
const officialUrl = ref('')
const detailError = ref('')
const expanded = ref<number | null>(null)
const chunks = ref(new Map<number, { text?: string; error?: string }>())

onMounted(async () => {
  dialog.value?.showModal()
  try {
    detail.value = await request<DocumentDetail>(url)
    if (props.docId.startsWith('web-') && detail.value.status === 'SUCCESS') {
      officialUrl.value = await webSource(props.docId).catch(() => '')
    }
  } catch (e) {
    detailError.value = e instanceof ApiError ? e.message : '详情加载失败'
  }
})

async function readChunk(index: number) {
  chunks.value.set(index, {})
  try {
    const text = await request<string>(url + '/chunks/' + index)
    if (!text) throw new Error()
    chunks.value.set(index, { text })
  } catch (e) {
    chunks.value.set(index, { error: e instanceof ApiError ? e.message : '正文加载失败' })
  }
}

function toggleChunk(index: number) {
  expanded.value = expanded.value === index ? null : index
  if (expanded.value !== null && !chunks.value.has(index)) void readChunk(index)
}
</script>

<template>
  <dialog ref="dialog" class="panel" aria-labelledby="document-heading"
          @cancel.prevent="emit('close')" @click.self="emit('close')">
    <header>
      <h2 id="document-heading">文档详情</h2>
      <button autofocus class="ghost" @click="emit('close')">关闭</button>
    </header>
    <div class="panel-body" tabindex="0">
      <p v-if="detailError" role="alert">{{ detailError }}</p>
      <p v-else-if="!detail" role="status">加载中…</p>
      <template v-else>
        <dl>
          <div><dt>文件</dt><dd>{{ detail.fileName }}</dd></div>
          <div><dt>标题</dt><dd>{{ detail.title }}</dd></div>
          <div><dt>版本</dt><dd>{{ detail.version }}</dd></div>
          <div>
            <dt>来源</dt>
            <dd>{{ detail.source || '—' }}
              <a v-if="officialUrl" :href="officialUrl" target="_blank" rel="noopener noreferrer">查看官网原文 ↗</a>
            </dd>
          </div>
          <div><dt>状态</dt><dd>{{ labels[detail.status] || detail.status }}</dd></div>
          <div><dt>分块数</dt><dd>{{ detail.chunkCount ?? 0 }}</dd></div>
          <div><dt>大小</dt><dd>{{ formatBytes(detail.sizeBytes) }}</dd></div>
          <div><dt>上传人</dt><dd>{{ detail.uploaderId }}</dd></div>
        </dl>
        <p class="sha">SHA-256　{{ detail.sha256 || '—' }}</p>
        <p v-if="detail.status === 'DELETED'" class="muted">原文件与检索向量已清理，保留文档信息供查阅。</p>
        <template v-else>
          <h3>分块明细 · {{ detail.chunks.length }}</h3>
          <p v-if="detail.chunks.length !== (detail.chunkCount ?? 0)" role="alert">
            清单与入库记录的分块数不一致，请刷新后重试。
          </p>
          <p v-if="!detail.chunks.length" class="muted">暂无分块</p>
          <article v-for="c in detail.chunks" :key="c.chunkIndex" :class="{ active: expanded === c.chunkIndex }">
            <div class="chunk-row">
              <span class="index">#{{ c.chunkIndex }}</span>
              <div class="chunk-meta">
                <strong>{{ c.sectionPath || '未命名章节' }}</strong>
                <small>{{ c.clause ? c.clause + ' · ' : '' }}{{ c.tokenCount ?? '—' }} tokens</small>
              </div>
              <button v-if="detail.status === 'SUCCESS'" class="ghost" :aria-expanded="expanded === c.chunkIndex"
                      @click="toggleChunk(c.chunkIndex)">
                {{ expanded === c.chunkIndex ? '收起' : '查看正文' }}
              </button>
            </div>
            <div v-if="expanded === c.chunkIndex" class="chunk-text" aria-live="polite">
              <div v-if="chunks.get(c.chunkIndex)?.error" role="alert">
                {{ chunks.get(c.chunkIndex)?.error }}
                <button @click="readChunk(c.chunkIndex)">重试</button>
              </div>
              <div v-else-if="chunks.get(c.chunkIndex)?.text">{{ chunks.get(c.chunkIndex)?.text }}</div>
              <span v-else>正在读取正文…</span>
            </div>
          </article>
        </template>
      </template>
    </div>
  </dialog>
</template>

<style scoped>
.panel {
  position: fixed; inset: 0 0 0 auto; margin: 0; padding: 0;
  width: min(600px, 100vw); max-width: 100vw; height: 100dvh; max-height: 100dvh;
  overflow: hidden; overscroll-behavior: contain; color: var(--ink);
  background: var(--surface); border: 0; border-left: 1px solid var(--rule); box-shadow: var(--e-3);
}
.panel[open] { display: flex; flex-direction: column; }
.panel::backdrop { background: #23201957; }
header, .chunk-row { display: flex; align-items: center; gap: var(--s-3); }
header { flex: none; justify-content: space-between; padding: 12px 18px; border-bottom: 1px solid var(--rule); }
h2, h3 { margin: 0; font: 600 var(--fs-18)/1.5 var(--font-display); }
h3 { margin: 20px 0 10px; font-size: var(--fs-15); }
.panel-body {
  flex: 1; min-height: 0; overflow-y: auto; overscroll-behavior-y: contain; overflow-wrap: anywhere;
  padding: 18px 18px calc(24px + env(safe-area-inset-bottom)); font-size: var(--fs-13);
}
dl { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px 16px; margin: 0; }
dt, small, .sha { color: var(--ink-2); font-size: var(--fs-12); }
dd { margin: 0; }
.sha, .index { font-family: var(--font-mono); }
[role=alert] { color: var(--danger); }
article { border-top: 1px solid var(--rule); }
.chunk-row { padding: 12px 0; }
.chunk-meta { flex: 1; min-width: 0; display: grid; gap: 2px; }
.chunk-row .index, .chunk-row button { color: var(--moss); flex: none; }
.chunk-row button { padding-inline: 6px; }
.chunk-text { padding: 14px; margin-bottom: 14px; background: #edf3ec; border-radius: var(--r-2); line-height: 1.8; white-space: pre-wrap; }
.active strong { color: var(--moss); }
@media(max-width: 480px) {
  dl > div:nth-child(-n+2) { grid-column: 1 / -1; }
  .panel-body { padding-inline: 14px; }
}
</style>
