<script setup lang="ts">
import { defineAsyncComponent, onMounted, onUnmounted, reactive, ref } from 'vue'
import DocumentDeleteDialog from '@/components/DocumentDeleteDialog.vue'
import PaginationBar from '@/components/PaginationBar.vue'
import EmptyState from '@/components/EmptyState.vue'
import ErrorBanner from '@/components/ErrorBanner.vue'
import { ApiError, request } from '@/api/client'
import { usePaged } from '@/utils/usePaged'
import { formatBytes, formatTime } from '@/utils/format'
import type { DocumentDeleteResult, DocumentDetail, DocumentItem, PageResult } from '@/api/types'

const DocumentPreview = defineAsyncComponent(() => import('@/components/DocumentPreview.vue'))
const preview = ref<DocumentItem | null>(null)
const dragging = ref(false)
const MAX_BYTES = 10 * 1024 * 1024
const ALLOWED_EXT = ['md', 'txt', 'pdf', 'docx']
const LABELS: Record<string, string> = {
  PENDING: '待处理', UPLOADING: '上传中', PROCESSING: '入库中', SUCCESS: '已入库',
  CLEANUP_FAILED: '清理待确认', FAILED: '入库失败', DELETING: '删除中', DELETE_FAILED: '删除失败', DELETED: '已删除', UNSUPPORTED: '格式不支持'
}

const paged = usePaged<DocumentItem>()
const status = ref('')
const uploadMsg = ref<string | null>(null)
const uploadErr = ref<string | null>(null)
const uploading = ref(false)
const fileInput = ref<HTMLInputElement | null>(null)
const form = reactive({ title: '', version: '', source: '' })

const detail = ref<DocumentDetail | null>(null)
const detailLoading = ref(false)
const detailErr = ref<string | null>(null)

const STATUS_TAG: Record<string, string> = {
  SUCCESS: 'ok',
  CLEANUP_FAILED: 'err', FAILED: 'err',
  UNSUPPORTED: 'warn',
  PROCESSING: 'brand',
  UPLOADING: 'brand',
  PENDING: '',
  DELETING: 'warn',
  DELETE_FAILED: 'err',
  DELETED: ''
}

const selected = ref<DocumentItem | null>(null)
const deleting = reactive(new Set<string>())
const leaving = reactive(new Set<string>())
const notices = ref<{ id: number; message: string; failed: boolean }[]>([])
let noticeId = 0
const timers = new Set<number>()
let poll: number | undefined
let disposed = false

function notify(message: string, failed = false) {
  const id = ++noticeId
  notices.value.push({ id, message, failed })
  const timer = window.setTimeout(() => {
    notices.value = notices.value.filter(n => n.id !== id)
    timers.delete(timer)
  }, failed ? 6500 : 3500)
  timers.add(timer)
}

function rowStatus(doc: DocumentItem) {
  return deleting.has(doc.docId) ? 'DELETING' : doc.status
}

async function confirmDelete() {
  const target = selected.value
  selected.value = null
  if (!target || deleting.has(target.docId)) return
  const id = target.docId
  deleting.add(id)
  uploadMsg.value = null
  try {
    const result = await request<DocumentDeleteResult>(`/api/admin/documents/${encodeURIComponent(id)}`, {
      method: 'DELETE'
    })
    if (disposed) return
    if (result?.documentId !== id || result.status !== 'DELETED') throw new Error()
    notify(`已删除「${target.fileName}」`)
    if (detail.value?.docId === id) detail.value = null
    if (!window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
      leaving.add(id)
      await new Promise(resolve => window.setTimeout(resolve, 190))
    }
  } catch (err) {
    if (!disposed) {
      const reason = err instanceof ApiError ? err.message : '删除结果未确认，请刷新查看'
      notify(`「${target.fileName}」${reason}`, true)
    }
  } finally {
    if (!disposed) await load()
    deleting.delete(id)
    leaving.delete(id)
  }
}

async function load() {
  window.clearTimeout(poll)
  await paged.run(() =>
    request<PageResult<DocumentItem>>('/api/admin/documents', {
      query: { page: paged.page.value, size: paged.size.value, status: status.value || undefined }
    })
  )
  if (disposed || paged.loading.value || paged.error.value) return
  const lastPage = Math.max(1, Math.ceil(paged.total.value / paged.size.value))
  if (paged.page.value > lastPage) {
    paged.page.value = lastPage
    await load()
    return
  }
  // 轮询只读取状态，绝不重新发起 DELETE。
  window.clearTimeout(poll)
  if (paged.items.value.some(doc => doc.status === 'DELETING')) {
    poll = window.setTimeout(load, 5000)
  }
}

function onStatusChange() {
  paged.resetPage()
  load()
}

function pickFile() {
  fileInput.value?.click()
}

async function onFileChosen(e: Event) {
  const input = e.target as HTMLInputElement
  const files = Array.from(input.files || [])
  input.value = ''
  await uploadFiles(files)
}

async function uploadFiles(files: File[]) {
  dragging.value = false
  if (uploading.value || files.length === 0) return
  if (files.length !== 1) {
    uploadMsg.value = null
    uploadErr.value = '请每次只上传一份文档'
    return
  }
  const file = files[0]

  uploadMsg.value = null
  uploadErr.value = null
  const ext = file.name.split('.').pop()?.toLowerCase() ?? ''
  if (!ALLOWED_EXT.includes(ext)) {
    uploadErr.value = `暂不支持 .${ext}，请选择 PDF、DOCX、MD 或 TXT`
    return
  }
  if (file.size > MAX_BYTES) {
    uploadErr.value = '文件超过 10MB 上限'
    return
  }

  const fd = new FormData()
  fd.append('file', file)
  if (form.title) fd.append('title', form.title)
  if (form.version) fd.append('version', form.version)
  if (form.source) fd.append('source', form.source)

  uploading.value = true
  try {
    const data = await request<{ code: number; message: string; status: string; chunkCount: number }>(
      '/api/admin/documents',
      { method: 'POST', formData: fd }
    )
    uploadMsg.value = `${data.message}（状态 ${data.status}，分块 ${data.chunkCount}）`
    form.title = ''
    form.version = ''
    form.source = ''
    await load()
  } catch (err) {
    uploadErr.value = err instanceof ApiError ? err.message : '上传失败'
    await load()
  } finally {
    uploading.value = false
  }
}

async function openDetail(docId: string) {
  detail.value = null
  detailErr.value = null
  detailLoading.value = true
  try {
    detail.value = await request<DocumentDetail>(`/api/admin/documents/${docId}`)
  } catch (e) {
    detailErr.value = e instanceof ApiError ? e.message : '详情加载失败'
  } finally {
    detailLoading.value = false
  }
}

onMounted(load)
onUnmounted(() => {
  disposed = true
  window.clearTimeout(poll)
  for (const timer of timers) window.clearTimeout(timer)
})
</script>

<template>
  <div class="page">
    <div class="page-head">
      <h1 class="page-title">文档管理</h1>
      <span class="page-note">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" aria-hidden="true">
          <circle cx="12" cy="12" r="9" />
          <path d="M12 11v6M12 7.6v.4" />
        </svg>
        按创建时间倒序，默认隐藏已删除文档
      </span>
    </div>

    <ErrorBanner :message="paged.error.value" @retry="load" />

    <section class="sheet upload">
      <div class="upload-fields">
        <label class="field">
          <span>标题</span>
          <input v-model="form.title" placeholder="可选，默认去扩展名文件名" />
        </label>
        <label class="field">
          <span>版本</span>
          <input v-model="form.version" placeholder="可选，默认 v1" />
        </label>
        <label class="field">
          <span>来源</span>
          <input v-model="form.source" placeholder="可选" />
        </label>
      </div>
      <div class="upload-action" :class="{ dragging }" @dragover.prevent="dragging = true"
           @dragleave.self="dragging = false" @drop.prevent="uploadFiles(Array.from($event.dataTransfer?.files || []))">
        <svg viewBox="0 0 32 32" width="32" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linejoin="round" stroke-linecap="round" aria-hidden="true">
          <path d="M5 12V6a2 2 0 012-2h12l8 8v14a2 2 0 01-2 2H7a2 2 0 01-2-2V12M19 4v8h8M11 19l5-5 5 5m-5-5v10"/>
        </svg>
        <div class="drop-copy">
          <strong>{{ dragging ? '松开以上传文件' : '拖入一份文档，或选择文件上传' }}</strong>
          <span>PDF · DOCX · MD · TXT　每份 ≤ 10 MB，暂不支持扫描件或混合扫描文档</span>
        </div>
        <button class="primary" :disabled="uploading" @click="pickFile">
          {{ uploading ? '正在上传与解析…' : '选择文件上传' }}
        </button>
        <input ref="fileInput" type="file" accept=".md,.txt,.pdf,.docx" hidden @change="onFileChosen" />
      </div>
      <div v-if="uploadMsg" class="upload-ok">{{ uploadMsg }}</div>
      <div v-if="uploadErr" class="upload-err">{{ uploadErr }}</div>
    </section>

    <div class="filters">
      <div class="filter-conds">
        <select v-model="status" aria-label="按状态筛选" @change="onStatusChange">
          <option value="">未删除文档</option>
          <option v-for="(label, key) in LABELS" :key="key" :value="key">{{ label }}</option>
        </select>
      </div>
      <span class="filter-sep" aria-hidden="true" />
      <div class="filter-actions">
        <button @click="load">刷新</button>
      </div>
    </div>

    <section class="sheet">
      <EmptyState
        v-if="!paged.items.value.length && !paged.loading.value"
        :text="status ? '没有符合条件的文档' : '还没有文档'"
        :hint="status ? '试试其他状态' : '可上传 PDF、DOCX、MD 或 TXT 文档'"
      />
      <div v-else class="table-scroll">
        <table class="records">
          <thead>
            <tr>
              <th>文件名</th><th>标题</th><th>版本</th><th>状态</th><th>分块</th><th>大小</th><th>创建时间</th>
              <th class="col-actions">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="d in paged.items.value" :key="d.docId" class="doc-row"
                :class="{ leaving: leaving.has(d.docId) }" :aria-busy="rowStatus(d) === 'DELETING'">
              <td data-label="文件名">{{ d.fileName }}</td>
              <td data-label="标题">{{ d.title }}</td>
              <td data-label="版本">{{ d.version }}</td>
              <td data-label="状态">
                <span class="tag doc-status" :class="STATUS_TAG[rowStatus(d)]">
                  <i v-if="rowStatus(d) === 'DELETING'" class="spinner" aria-hidden="true" />
                  {{ LABELS[rowStatus(d)] || d.status }}
                </span>
                <div v-if="d.errorMessage && !deleting.has(d.docId)" class="muted td-wrap">{{ d.errorMessage }}</div>
              </td>
              <td data-label="分块">{{ d.chunkCount }}</td>
              <td data-label="大小" class="nowrap">{{ formatBytes(d.sizeBytes) }}</td>
              <td data-label="创建时间" class="nowrap">{{ formatTime(d.createdAt) }}</td>
              <td data-label="操作" class="nowrap col-actions">
                <button class="ghost" :disabled="deleting.has(d.docId)" @click="openDetail(d.docId)">详情</button>
                <button v-if="d.status === 'SUCCESS' && /\.(pdf|docx)$/i.test(d.fileName)"
                        class="ghost" :disabled="deleting.has(d.docId)" @click="preview = d">对照预览</button>
                <button v-if="['SUCCESS', 'DELETE_FAILED', 'CLEANUP_FAILED'].includes(d.status)" class="ghost remove"
                        :disabled="deleting.has(d.docId)" @click="selected = d">
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                    <path d="M3 6h18m-12 0V3h6v3M5 6l1 14a1 1 0 0 0 1 1h10a1 1 0 0 0 1-1l1-14M10 10v7m4-7v7" />
                  </svg>
                  {{ deleting.has(d.docId) ? '删除中' : d.status === 'CLEANUP_FAILED' ? '手动清理' : d.status === 'DELETE_FAILED' ? '重新删除' : '删除' }}
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <div class="sheet-foot">
        <PaginationBar
          :total="paged.total.value"
          :page="paged.page.value"
          :size="paged.size.value"
          @change="(p) => { paged.page.value = p; load() }"
          @size-change="(s) => { paged.setSize(s); load() }"
        />
      </div>
    </section>

    <DocumentPreview v-if="preview" :doc="preview" @close="preview = null" />
    <DocumentDeleteDialog v-if="selected" :document="selected" @cancel="selected = null" @confirm="confirmDelete" />
    <TransitionGroup name="notice" tag="div" class="notices" aria-live="polite">
      <div v-for="n in notices" :key="n.id" class="notice" :class="{ failed: n.failed }">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <circle cx="12" cy="12" r="9" /><path :d="n.failed ? 'M12 8v5m0 3v.1' : 'm8 12 3 3 5-6'" />
        </svg>
        {{ n.message }}
      </div>
    </TransitionGroup>

    <div v-if="detail || detailLoading || detailErr" class="overlay" @click.self="detail = null">
      <aside class="panel" role="dialog" aria-modal="true" aria-label="文档详情">
        <header class="panel-head">
          <h2>文档详情</h2>
          <button class="ghost" @click="detail = null">关闭</button>
        </header>

        <div class="panel-body">
          <div v-if="detailLoading" class="muted">加载中…</div>
          <div v-else-if="detailErr" class="upload-err">{{ detailErr }}</div>
          <template v-else-if="detail">
            <dl class="meta">
              <div><dt>文件</dt><dd>{{ detail.fileName }}</dd></div>
              <div><dt>标题</dt><dd>{{ detail.title }}</dd></div>
              <div><dt>版本</dt><dd>{{ detail.version }}</dd></div>
              <div><dt>来源</dt><dd>{{ detail.source }}</dd></div>
              <div><dt>状态</dt><dd>{{ LABELS[detail.status] || detail.status }}</dd></div>
              <div><dt>分块数</dt><dd>{{ detail.chunkCount }}</dd></div>
              <div><dt>大小</dt><dd>{{ formatBytes(detail.sizeBytes) }}</dd></div>
              <div><dt>上传人</dt><dd>{{ detail.uploaderId }}</dd></div>
            </dl>
            <p class="sha">sha256: {{ detail.sha256 }}</p>

            <p v-if="detail.status === 'DELETED'" class="muted">原文件与检索向量已清理，保留文档信息供查阅。</p>
            <h3 class="sub-title">
              分块预览（{{ detail.chunks.length }} / chunkCount={{ detail.chunkCount }}）
            </h3>
            <div v-if="detail.chunks.length !== detail.chunkCount" class="upload-err">
              分块条数与 chunkCount 不一致，属数据问题，请反馈后端。
            </div>
            <div class="table-scroll chunks">
              <table class="records">
                <thead><tr><th>#</th><th>章节路径</th><th>条款</th><th>token</th></tr></thead>
                <tbody>
                  <tr v-for="c in detail.chunks" :key="c.chunkIndex">
                    <td data-label="序号">{{ c.chunkIndex }}</td>
                    <td data-label="章节路径" class="td-wrap">{{ c.sectionPath }}</td>
                    <td data-label="条款">{{ c.clause || '-' }}</td>
                    <td data-label="token">{{ c.tokenCount ?? '-' }}</td>
                  </tr>
                </tbody>
              </table>
            </div>
          </template>
        </div>
      </aside>
    </div>
  </div>
</template>

<style scoped>
.doc-status, .doc-row .remove { display: inline-flex; align-items: center; gap: 5px; white-space: nowrap; }
.doc-row .remove { vertical-align: middle; transition: color .18s, background .18s; }
.doc-row .remove svg, .spinner { width: 15px; height: 15px; }
.doc-row button.remove:hover:not(:disabled), .doc-row button.remove:focus-visible {
  background: var(--danger-soft); color: var(--danger);
}
.spinner { border: 2px solid currentColor; border-right-color: transparent; border-radius: 50%; }
.notices {
  position: fixed; z-index: 80; inset: 20px 0 auto; margin: auto; width: min(420px, calc(100% - 32px));
  display: grid; gap: 8px; justify-items: center; pointer-events: none;
}
.notice {
  display: flex; align-items: center; gap: 9px; padding: 12px 18px; max-width: 100%; overflow-wrap: anywhere;
  border-radius: var(--r-2); background: var(--moss); color: white; box-shadow: var(--e-3); font-size: var(--fs-13);
}
.notice svg { width: 18px; flex-shrink: 0; }
.notice.failed { background: var(--danger); }
@media (prefers-reduced-motion: no-preference) {
  .spinner { animation: spin .9s linear infinite; }
  .doc-row { transition: opacity .18s, transform .18s; }
  .doc-row.leaving { opacity: 0; transform: translateX(6px); }
  .notice-enter-active, .notice-leave-active { transition: opacity .2s, transform .2s; }
  .notice-enter-from, .notice-leave-to { opacity: 0; transform: translateY(-8px); }
}
@keyframes spin { to { transform: rotate(360deg); } }
.upload { padding: var(--s-4); }
.upload-fields {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(200px, 1fr));
  gap: var(--s-3);
}
.upload-action {
  display: flex; flex-wrap: wrap; align-items: center; gap: 14px; margin-top: var(--s-3);
  background: #f5f8f3; color: var(--moss); border: 1px dashed #adc0ac; border-radius: 12px;
  padding: 16px 20px; transition: background-color .2s, border-color .2s;
}
.upload-action.dragging { background: #e3efde; border-color: var(--moss); }
.drop-copy { display: grid; flex: 1 1 230px; gap: 4px; pointer-events: none; }
.drop-copy strong { font-size: var(--fs-14); }
.drop-copy span { font-size: var(--fs-12); color: var(--ink-2); }
.upload-ok { margin-top: var(--s-2); color: var(--ok); font-size: var(--fs-13); }
.upload-err { margin-top: var(--s-2); color: var(--danger); font-size: var(--fs-13); }

.overlay {
  position: fixed;
  inset: 0;
  z-index: 60;
  display: flex;
  justify-content: flex-end;
  background: rgba(35, 32, 25, 0.34);
}
.panel {
  width: min(560px, 100vw);
  height: 100%;
  display: flex;
  flex-direction: column;
  background: var(--surface);
  border-left: 1px solid var(--rule);
  box-shadow: var(--e-3);
}
.panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--s-3);
  padding: var(--s-3) var(--s-4);
  border-bottom: 1px solid var(--rule);
}
.panel-head h2 { margin: 0; font-family: var(--font-display); font-size: var(--fs-18); font-weight: 600; }
.panel-body { flex: 1; min-height: 0; overflow-y: auto; padding: var(--s-4); }

.meta { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: var(--s-2) var(--s-4); margin: 0; font-size: var(--fs-13); }
.meta dt { color: var(--ink-2); font-size: var(--fs-12); }
.meta dd { margin: 0; word-break: break-word; }
.sha { margin: var(--s-3) 0 0; font-family: var(--font-mono); font-size: var(--fs-12); color: var(--ink-2); word-break: break-all; }

.sub-title { margin: var(--s-4) 0 var(--s-2); font-family: var(--font-display); font-size: var(--fs-15); font-weight: 600; }
.chunks { border: 1px solid var(--rule); border-radius: var(--r-1); margin-top: var(--s-2); }

@media (max-width: 767px) {
  .meta { grid-template-columns: 1fr; }
  .panel { width: 100vw; border-left: 0; }
}
</style>
