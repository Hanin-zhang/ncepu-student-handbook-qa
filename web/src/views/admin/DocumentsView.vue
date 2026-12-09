<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import PaginationBar from '@/components/PaginationBar.vue'
import EmptyState from '@/components/EmptyState.vue'
import ErrorBanner from '@/components/ErrorBanner.vue'
import { request } from '@/api/client'
import { ApiError } from '@/api/client'
import { usePaged } from '@/utils/usePaged'
import { formatBytes, formatTime } from '@/utils/format'
import type { DocumentDetail, DocumentItem, PageResult } from '@/api/types'

const MAX_BYTES = 10 * 1024 * 1024
const ALLOWED_EXT = ['md', 'txt']
const STATUSES = ['PENDING', 'UPLOADING', 'PROCESSING', 'SUCCESS', 'FAILED', 'DELETING', 'DELETED', 'UNSUPPORTED']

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
  FAILED: 'err',
  UNSUPPORTED: 'warn',
  PROCESSING: 'brand',
  UPLOADING: 'brand',
  PENDING: '',
  DELETING: 'warn',
  DELETED: ''
}

function load() {
  return paged.run(() =>
    request<PageResult<DocumentItem>>('/api/admin/documents', {
      query: { page: paged.page.value, size: paged.size.value, status: status.value || undefined }
    })
  )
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
  const file = input.files?.[0]
  input.value = ''
  if (!file) return

  uploadMsg.value = null
  uploadErr.value = null
  const ext = file.name.split('.').pop()?.toLowerCase() ?? ''
  if (!ALLOWED_EXT.includes(ext)) {
    uploadErr.value = `暂不支持 .${ext}，请转为 .md / .txt`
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
</script>

<template>
  <div class="page">
    <div class="page-head">
      <h1 class="page-title">文档管理</h1>
      <span class="page-sub">一期不做删除；列表按创建时间倒序</span>
    </div>

    <ErrorBanner :message="paged.error.value" @retry="load" />

    <div class="card upload-card">
      <div class="toolbar">
        <input v-model="form.title" placeholder="标题（可选，默认去扩展名文件名）" />
        <input v-model="form.version" placeholder="版本（可选，默认 v1）" style="width: 160px" />
        <input v-model="form.source" placeholder="来源（可选）" style="width: 180px" />
        <button class="primary" :disabled="uploading" @click="pickFile">
          {{ uploading ? '上传中…' : '选择文件上传（.md / .txt，≤10MB）' }}
        </button>
        <input ref="fileInput" type="file" accept=".md,.txt" hidden @change="onFileChosen" />
      </div>
      <div v-if="uploadMsg" class="upload-ok">{{ uploadMsg }}</div>
      <div v-if="uploadErr" class="upload-err">{{ uploadErr }}</div>
    </div>

    <div class="toolbar">
      <select v-model="status" @change="onStatusChange">
        <option value="">全部状态</option>
        <option v-for="s in STATUSES" :key="s" :value="s">{{ s }}</option>
      </select>
      <button @click="load">刷新</button>
    </div>

    <div class="card">
      <EmptyState v-if="!paged.items.value.length && !paged.loading.value" text="没有文档" hint="先上传一份 .md" />
      <table v-else>
        <thead>
          <tr>
            <th>文件名</th><th>标题</th><th>版本</th><th>状态</th><th>分块</th><th>大小</th><th>创建时间</th><th></th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="d in paged.items.value" :key="d.docId">
            <td>{{ d.fileName }}</td>
            <td>{{ d.title }}</td>
            <td>{{ d.version }}</td>
            <td>
              <span class="tag" :class="STATUS_TAG[d.status] ?? ''">{{ d.status }}</span>
              <div v-if="d.errorMessage" class="muted td-wrap">{{ d.errorMessage }}</div>
            </td>
            <td>{{ d.chunkCount }}</td>
            <td class="nowrap">{{ formatBytes(d.sizeBytes) }}</td>
            <td class="nowrap">{{ formatTime(d.createdAt) }}</td>
            <td class="nowrap"><button class="ghost" @click="openDetail(d.docId)">详情</button></td>
          </tr>
        </tbody>
      </table>
      <PaginationBar :total="paged.total.value" :page="paged.page.value" :size="paged.size.value"
        @change="(p) => { paged.page.value = p; load() }" />
    </div>

    <div v-if="detail || detailLoading || detailErr" class="drawer-mask" @click.self="detail = null">
      <div class="drawer">
        <div class="drawer-head">
          <strong>文档详情</strong>
          <button class="ghost" @click="detail = null">关闭</button>
        </div>
        <div v-if="detailLoading" class="muted">加载中…</div>
        <div v-else-if="detailErr" class="upload-err">{{ detailErr }}</div>
        <div v-else-if="detail">
          <div class="meta-grid">
            <div><span class="muted">文件</span>{{ detail.fileName }}</div>
            <div><span class="muted">标题</span>{{ detail.title }}</div>
            <div><span class="muted">版本</span>{{ detail.version }}</div>
            <div><span class="muted">来源</span>{{ detail.source }}</div>
            <div><span class="muted">状态</span>{{ detail.status }}</div>
            <div><span class="muted">分块数</span>{{ detail.chunkCount }}</div>
            <div><span class="muted">大小</span>{{ formatBytes(detail.sizeBytes) }}</div>
            <div><span class="muted">上传人</span>{{ detail.uploaderId }}</div>
          </div>
          <div class="muted sha">sha256: {{ detail.sha256 }}</div>

          <h3 class="sub-title">
            分块预览（{{ detail.chunks.length }} / chunkCount={{ detail.chunkCount }}）
          </h3>
          <div v-if="detail.chunks.length !== detail.chunkCount" class="upload-err">
            分块条数与 chunkCount 不一致，属数据问题，请反馈后端。
          </div>
          <table>
            <thead><tr><th>#</th><th>章节路径</th><th>条款</th><th>token</th></tr></thead>
            <tbody>
              <tr v-for="c in detail.chunks" :key="c.chunkIndex">
                <td>{{ c.chunkIndex }}</td>
                <td class="td-wrap">{{ c.sectionPath }}</td>
                <td>{{ c.clause || '-' }}</td>
                <td>{{ c.tokenCount ?? '-' }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.upload-card { margin-bottom: 12px; }
.upload-ok { color: var(--ok); font-size: 13px; margin-top: 6px; }
.upload-err { color: var(--danger); font-size: 13px; margin-top: 6px; }
.drawer-mask { position: fixed; inset: 0; background: rgba(15, 23, 42, 0.35); display: flex; justify-content: flex-end; z-index: 50; }
.drawer { width: 560px; background: #fff; height: 100%; overflow-y: auto; padding: 16px 18px; box-shadow: var(--shadow); }
.drawer-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px; }
.meta-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 6px 12px; font-size: 13px; }
.meta-grid span { display: inline-block; width: 56px; color: var(--text-3); }
.sha { font-size: 11px; margin-top: 8px; word-break: break-all; }
.sub-title { font-size: 14px; margin: 16px 0 8px; }
</style>
