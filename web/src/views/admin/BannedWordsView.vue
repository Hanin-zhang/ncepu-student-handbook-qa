<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import PaginationBar from '@/components/PaginationBar.vue'
import EmptyState from '@/components/EmptyState.vue'
import ErrorBanner from '@/components/ErrorBanner.vue'
import { ApiError, request, requestVoid } from '@/api/client'
import { usePaged } from '@/utils/usePaged'
import { formatTime } from '@/utils/format'
import type { BannedWord, PageResult } from '@/api/types'

const paged = usePaged<BannedWord>()
const enabledFilter = ref<string>('')
const formError = ref<string | null>(null)
const editing = ref<BannedWord | null>(null)
const form = reactive({ word: '', scope: 'BOTH', enabled: true })
const saving = ref(false)

const SCOPES = ['QUESTION', 'ANSWER', 'BOTH']

function load() {
  return paged.run(() =>
    request<PageResult<BannedWord>>('/api/admin/banned-words', {
      query: {
        page: paged.page.value,
        size: paged.size.value,
        enabled: enabledFilter.value === '' ? undefined : enabledFilter.value
      }
    })
  )
}

function startCreate() {
  editing.value = null
  form.word = ''
  form.scope = 'BOTH'
  form.enabled = true
  formError.value = null
}

function startEdit(row: BannedWord) {
  editing.value = row
  form.word = row.word
  form.scope = row.scope
  form.enabled = row.enabled
  formError.value = null
}

async function save() {
  const word = form.word.trim()
  if (!word) {
    formError.value = '词条不能为空'
    return
  }
  saving.value = true
  formError.value = null
  try {
    if (editing.value) {
      await request<BannedWord>(`/api/admin/banned-words/${editing.value.id}`, {
        method: 'PUT',
        body: { word, scope: form.scope, enabled: form.enabled, matchType: editing.value.matchType }
      })
    } else {
      await request<BannedWord>('/api/admin/banned-words', {
        method: 'POST',
        body: { word, scope: form.scope, enabled: form.enabled }
      })
    }
    startCreate()
    await load()
  } catch (e) {
    formError.value = e instanceof ApiError ? e.message : '保存失败'
  } finally {
    saving.value = false
  }
}

async function toggle(row: BannedWord) {
  try {
    await request<BannedWord>(`/api/admin/banned-words/${row.id}`, {
      method: 'PUT',
      body: { word: row.word, scope: row.scope, enabled: !row.enabled, matchType: row.matchType }
    })
    await load()
  } catch (e) {
    formError.value = e instanceof ApiError ? e.message : '更新失败'
  }
}

async function remove(row: BannedWord) {
  if (!confirm(`确认删除「${row.word}」？如只是想临时放行，建议用“停用”。`)) return
  try {
    await requestVoid(`/api/admin/banned-words/${row.id}`, { method: 'DELETE' })
    await load()
  } catch (e) {
    formError.value = e instanceof ApiError ? e.message : '删除失败'
  }
}

onMounted(load)
</script>

<template>
  <div class="page">
    <div class="page-head">
      <h1 class="page-title">违禁词</h1>
      <span class="page-note">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" aria-hidden="true">
          <circle cx="12" cy="12" r="9" />
          <path d="M12 11v6M12 7.6v.4" />
        </svg>
        停用与删除同样立即生效，优先用停用以保留记录
      </span>
    </div>

    <ErrorBanner :message="paged.error.value" @retry="load" />

    <section class="sheet editor">
      <div class="editor-grid">
        <label class="field word-field">
          <span>词条</span>
          <input v-model="form.word" placeholder="1~128 字" />
        </label>
        <label class="field">
          <span>作用域</span>
          <select v-model="form.scope">
            <option v-for="s in SCOPES" :key="s" :value="s">{{ s }}</option>
          </select>
        </label>
        <label class="check"><input v-model="form.enabled" type="checkbox" /> 启用</label>
        <div class="editor-actions">
          <button class="primary" :disabled="saving" @click="save">
            {{ editing ? `保存修改 #${editing.id}` : '新增' }}
          </button>
          <button v-if="editing" class="ghost" @click="startCreate">取消编辑</button>
        </div>
      </div>
      <div v-if="formError" class="form-error">{{ formError }}</div>
    </section>

    <div class="filters">
      <div class="filter-conds">
        <select v-model="enabledFilter" aria-label="按启用状态筛选" @change="paged.resetPage(); load()">
          <option value="">全部</option>
          <option value="true">仅启用</option>
          <option value="false">仅停用</option>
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
        text="还没有词条"
        hint="用上方的表单新增第一条；也可以先切到「全部」看看是不是被筛选条件挡住了"
      />
      <div v-else class="table-scroll">
        <table class="records">
          <thead>
            <tr>
              <th>ID</th><th>词条</th><th>作用域</th><th>匹配</th><th>状态</th><th>更新时间</th>
              <th class="col-actions">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="w in paged.items.value" :key="w.id">
              <td data-label="ID" class="td-mono">{{ w.id }}</td>
              <td data-label="词条">{{ w.word }}</td>
              <td data-label="作用域"><span class="tag">{{ w.scope }}</span></td>
              <td data-label="匹配" class="muted">{{ w.matchType }}</td>
              <td data-label="状态"><span class="tag" :class="w.enabled ? 'ok' : 'warn'">{{ w.enabled ? '启用' : '停用' }}</span></td>
              <td data-label="更新时间" class="nowrap">{{ formatTime(w.updatedAt) }}</td>
              <td data-label="操作" class="nowrap col-actions">
                <button class="ghost" @click="startEdit(w)">编辑</button>
                <button class="ghost" @click="toggle(w)">{{ w.enabled ? '停用' : '启用' }}</button>
                <button class="ghost danger" @click="remove(w)">删除</button>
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
  </div>
</template>

<style scoped>
.editor { padding: var(--s-4); }
.editor-grid {
  display: grid;
  grid-template-columns: minmax(0, 420px) minmax(0, 200px) auto auto;
  align-items: end;
  justify-content: start;
  gap: var(--s-3);
}
.word-field { min-width: 0; }
.check { padding-bottom: 8px; }
.editor-actions { display: flex; flex-wrap: wrap; gap: var(--s-2); }
.form-error { margin-top: var(--s-2); color: var(--danger); font-size: var(--fs-13); }

@media (max-width: 1023px) {
  .editor-grid { grid-template-columns: 1fr 1fr; }
  .word-field { grid-column: 1 / -1; }
}
@media (max-width: 767px) {
  .editor-grid { grid-template-columns: 1fr; align-items: stretch; }
  .word-field { grid-column: auto; }
  .check { padding-bottom: 0; min-height: 44px; }
}
</style>
