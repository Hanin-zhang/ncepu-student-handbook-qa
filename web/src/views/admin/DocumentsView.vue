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
      <span class="page-note">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" aria-hidden="true">
          <circle cx="12" cy="12" r="9" />
          <path d="M12 11v6M12 7.6v.4" />
        </svg>
        一期不做删除；列表按创建时间倒序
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
      <div class="upload-action">
        <button class="primary" :disabled="uploading" @click="pickFile">
          {{ uploading ? '上传中…' : '选择文件上传（.md / .txt，≤10MB）' }}
        </button>
        <input ref="fileInput" type="file" accept=".md,.txt" hidden @change="onFileChosen" />
      </div>
      <div v-if="uploadMsg" class="upload-ok">{{ uploadMsg }}</div>
      <div v-if="uploadErr" class="upload-err">{{ uploadErr }}</div>
    </section>

    <div class="filters">
      <div class="filter-conds">
        <select v-model="status" aria-label="按状态筛选" @change="onStatusChange">
          <option value="">全部状态</option>
          <option v-for="s in STATUSES" :key="s" :value="s">{{ s }}</option>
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
        text="还没有文档"
        hint="用上方的上传区传一份 .md / .txt 试试"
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
            <tr v-for="d in paged.items.value" :key="d.docId">
              <td data-label="文件名">{{ d.fileName }}</td>
              <td data-label="标题">{{ d.title }}</td>
              <td data-label="版本">{{ d.version }}</td>
              <td data-label="状态">
                <span class="tag" :class="STATUS_TAG[d.status] ?? ''">{{ d.status }}</span>
                <div v-if="d.errorMessage" class="muted td-wrap">{{ d.errorMessage }}</div>
              </td>
              <td data-label="分块">{{ d.chunkCount }}</td>
              <td data-label="大小" class="nowrap">{{ formatBytes(d.sizeBytes) }}</td>
              <td data-label="创建时间" class="nowrap">{{ formatTime(d.createdAt) }}</td>
              <td data-label="操作" class="nowrap col-actions">
                <button class="ghost" @click="openDetail(d.docId)">详情</button>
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
              <div><dt>状态</dt><dd>{{ detail.status }}</dd></div>
              <div><dt>分块数</dt><dd>{{ detail.chunkCount }}</dd></div>
              <div><dt>大小</dt><dd>{{ formatBytes(detail.sizeBytes) }}</dd></div>
              <div><dt>上传人</dt><dd>{{ detail.uploaderId }}</dd></div>
            </dl>
            <p class="sha">sha256: {{ detail.sha256 }}</p>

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
.upload { padding: var(--s-4); }
.upload-fields {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(200px, 1fr));
  gap: var(--s-3);
}
.upload-action { display: flex; flex-wrap: wrap; gap: var(--s-2); margin-top: var(--s-3); }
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
