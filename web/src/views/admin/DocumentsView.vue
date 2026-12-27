<script setup lang="ts">
import { defineAsyncComponent, nextTick, onMounted, onUnmounted, reactive, ref } from 'vue'
import DocumentDetails from '@/components/DocumentDetails.vue'
import DocumentDeleteDialog from '@/components/DocumentDeleteDialog.vue'
import WebPolicyImport from '@/components/WebPolicyImport.vue'
import PaginationBar from '@/components/PaginationBar.vue'
import EmptyState from '@/components/EmptyState.vue'
import ErrorBanner from '@/components/ErrorBanner.vue'
import { ApiError, request } from '@/api/client'
import { usePaged } from '@/utils/usePaged'
import { formatBytes, formatTime } from '@/utils/format'
import type { DocumentDeleteResult, DocumentItem, PageResult } from '@/api/types'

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

const pendingFile = ref<File | null>(null)
const detailId = ref<string | null>(null)
const webMode = ref(false)
const importer = ref<InstanceType<typeof WebPolicyImport>>()
const uploadSection = ref<HTMLElement>()

async function checkForUpdates(docId: string) {
  webMode.value = true
  await nextTick()
  uploadSection.value?.scrollIntoView({ block: 'start' })
  await importer.value?.checkForUpdates(docId)
}

function webImported(message: string) {
  notify(message)
  status.value = ''
  onStatusChange()
}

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
    notify(`已删除「${target.title || target.fileName}」`)
    if (detailId.value === id) detailId.value = null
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

function onFileChosen(e: Event) {
  const input = e.target as HTMLInputElement
  const files = Array.from(input.files || [])
  input.value = ''
  selectFile(files)
}

function selectFile(files: File[]) {
  dragging.value = false
  if (uploading.value || files.length === 0) return
  pendingFile.value = null
  uploadMsg.value = null
  uploadErr.value = null
  if (files.length !== 1) {
    uploadErr.value = '请每次只上传一份文档'
    return
  }
  const file = files[0]

  const ext = file.name.split('.').pop()?.toLowerCase() ?? ''
  if (!file.name.includes('.') || !ALLOWED_EXT.includes(ext)) {
    uploadErr.value = `暂不支持 .${ext}，请选择 PDF、DOCX、MD 或 TXT`
    return
  }
  if (file.size > MAX_BYTES) {
    uploadErr.value = '文件超过 10MB 上限'
    return
  }

  if (!file.size) {
    uploadErr.value = '不能上传空文件'
    return
  }
  pendingFile.value = file
}

function clearFile() {
  pendingFile.value = null
  uploadErr.value = null
  form.title = ''
  form.version = ''
  form.source = ''
}

async function confirmUpload() {
  const file = pendingFile.value
  if (!file || uploading.value) return
  uploadErr.value = null
  const fd = new FormData()
  fd.append('file', file)
  for (const [key, value] of Object.entries(form)) {
    if (value.trim()) fd.append(key, value.trim())
  }

  uploading.value = true
  try {
    const data = await request<{ message: string; chunkCount: number }>(
      '/api/admin/documents',
      { method: 'POST', formData: fd }
    )
    uploadMsg.value = data.message || `入库成功，共 ${data.chunkCount} 个分块`
    clearFile()
    paged.resetPage()
    await load()
  } catch (err) {
    uploadErr.value = err instanceof ApiError ? err.message : '上传失败'
    await load()
  } finally {
    uploading.value = false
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
        已入库 → 格式不支持 → 入库失败，组内按创建时间倒序；默认隐藏已删除文档
      </span>
    </div>

    <ErrorBanner :message="paged.error.value" @retry="load" />

    <section ref="uploadSection" class="sheet upload">
      <div class="import-types" role="group" aria-label="导入方式">
        <button :aria-pressed="!webMode" :disabled="importer?.busy" @click="webMode = false">
          <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M14 3H5v18h14V8l-5-5Zm0 0v5h5M8 12h8M8 16h5" /></svg>
          本地文件
        </button>
        <button :aria-pressed="webMode" :disabled="uploading" @click="webMode = true">
          <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M9 15l6-6m-5 0 4-4a4 4 0 0 1 6 6l-4 4m-2 0-4 4a4 4 0 0 1-6-6l4-4" /></svg>
          官网链接
        </button>
      </div>
      <WebPolicyImport v-show="webMode" ref="importer" @complete="webImported" @refresh="load" />
      <template v-if="!webMode">
      <div class="upload-fields">
        <label class="field">
          <span>标题</span>
          <input :disabled="uploading" v-model="form.title" placeholder="可选，默认使用不含扩展名的文件名" />
        </label>
        <label class="field">
          <span>版本</span>
          <input :disabled="uploading" v-model="form.version" placeholder="可选，默认 v1" />
        </label>
        <label class="field">
          <span>来源</span>
          <input :disabled="uploading" v-model="form.source" placeholder="可选，默认使用原文件名" />
        </label>
      </div>
      <div class="upload-action" :class="{ dragging }" @dragover.prevent="dragging = !uploading"
           @dragleave.self="dragging = false" @drop.prevent="selectFile(Array.from($event.dataTransfer?.files || []))">
        <svg viewBox="0 0 32 32" width="32" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linejoin="round" stroke-linecap="round" aria-hidden="true">
          <path d="M5 12V6a2 2 0 012-2h12l8 8v14a2 2 0 01-2 2H7a2 2 0 01-2-2V12M19 4v8h8M11 19l5-5 5 5m-5-5v10"/>
        </svg>
        <div class="drop-copy" aria-live="polite">
          <strong v-if="dragging">松开以选择文件</strong>
          <strong v-else-if="pendingFile">{{ pendingFile.name }} · {{ formatBytes(pendingFile.size) }}</strong>
          <strong v-else>拖入一份文档，或点击选择文件</strong>
          <span>PDF · DOCX · MD · TXT　每份 ≤ 10 MB，暂不支持扫描件或混合扫描文档</span>
          <span>PDF、DOCX 文档的分块解析效果有限，建议选用 Markdown 以获得更好效果</span>
        </div>
        <div class="file-actions">
          <button v-if="pendingFile" class="ghost" :disabled="uploading" @click="clearFile">移除</button>
          <button :disabled="uploading" @click="pickFile">{{ pendingFile ? '更换文件' : '选择文件' }}</button>
        </div>
        <input ref="fileInput" type="file" accept=".md,.txt,.pdf,.docx" hidden @change="onFileChosen" />
      </div>
      <div class="upload-footer">
        <div aria-live="polite">
          <div v-if="uploadErr" class="upload-err">{{ uploadErr }}</div>
          <div v-else-if="uploadMsg" class="upload-ok">{{ uploadMsg }}</div>
        </div>
        <button class="primary" :disabled="!pendingFile || uploading" @click="confirmUpload">
          {{ uploading ? '正在上传与解析…' : '确认上传' }}
        </button>
      </div>
      </template>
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
        :hint="status ? '试试其他状态' : '可上传本地文件或导入官网政策链接'"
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
              <td data-label="标题" class="td-wrap">{{ d.title }}</td>
              <td data-label="版本">
                {{ d.version }}
                <span v-if="d.webActive != null && rowStatus(d) === 'SUCCESS'" class="tag"
                      :class="{ brand: d.webActive }">{{ d.webActive ? '官网现行版' : '官网历史版' }}</span>
              </td>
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
                <button class="ghost" :disabled="deleting.has(d.docId)" @click="detailId = d.docId">详情</button>
                <button v-if="d.webActive && rowStatus(d) === 'SUCCESS'" class="ghost"
                        :disabled="uploading || importer?.busy" @click="checkForUpdates(d.docId)">检查更新</button>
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

    <DocumentDetails v-if="detailId" :key="detailId" :doc-id="detailId" :labels="LABELS" @close="detailId = null" />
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
.upload { padding: var(--s-4); margin-bottom: var(--s-4); scroll-margin-top: var(--s-4); }
.import-types { display: inline-flex; margin-bottom: var(--s-4); padding: 3px; gap: 2px; border-radius: var(--r-2); background: var(--paper); }
.import-types button {
  display: inline-flex; align-items: center; justify-content: center; gap: 6px;
  border-color: transparent; background: transparent; color: var(--ink-2); border-radius: 6px;
  transition: background .16s, color .16s;
}
.import-types button[aria-pressed="true"] { background: var(--moss); border-color: var(--moss); color: white; }
.import-types svg { width: 16px; height: 16px; fill: none; stroke: currentColor; stroke-linecap: round; stroke-linejoin: round; stroke-width: 1.7; }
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
.drop-copy { display: grid; flex: 1 1 230px; gap: 4px; min-width: 0; overflow-wrap: anywhere; pointer-events: none; }
.drop-copy strong { font-size: 14px; }
.drop-copy span { font-size: var(--fs-12); color: var(--ink-2); }
.upload-ok { margin-top: var(--s-2); color: var(--ok); font-size: var(--fs-13); }
.upload-err { margin-top: var(--s-2); color: var(--danger); font-size: var(--fs-13); }

.file-actions, .upload-footer { display: flex; align-items: center; gap: var(--s-2); }
.upload-footer { justify-content: space-between; margin-top: var(--s-3); }
.upload-footer button { min-width: 116px; flex-shrink: 0; }
@media (max-width: 560px) {
  .import-types { display: flex; }
  .import-types button { flex: 1; padding-inline: 4px; }
  .doc-row td.col-actions { width: auto; white-space: normal; }
  .file-actions { margin-left: auto; }
  .upload-footer { display: grid; grid-template-columns: 1fr; }
  .upload-action { padding: var(--s-3); }
}
</style>
