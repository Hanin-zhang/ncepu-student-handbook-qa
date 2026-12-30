<script setup lang="ts">
import { onMounted, reactive } from 'vue'
import PaginationBar from '@/components/PaginationBar.vue'
import EmptyState from '@/components/EmptyState.vue'
import ErrorBanner from '@/components/ErrorBanner.vue'
import { request } from '@/api/client'
import { usePaged } from '@/utils/usePaged'
import { formatTime } from '@/utils/format'
import type { ChatLogItem, PageResult } from '@/api/types'

const paged = usePaged<ChatLogItem>()
const filters = reactive({ refused: '', userId: '', from: '', to: '' })

const STATUS_TAG: Record<string, string> = { OK: 'ok', REFUSED: 'warn', ERROR: 'err', PENDING: 'brand', REVIEWING: 'warn' }

function load() {
  return paged.run(() =>
    request<PageResult<ChatLogItem>>('/api/admin/chat-logs', {
      query: {
        page: paged.page.value,
        size: paged.size.value,
        refused: filters.refused === '' ? undefined : filters.refused,
        userId: filters.userId || undefined,
        from: filters.from || undefined,
        to: filters.to || undefined
      }
    })
  )
}

function applyFilters() {
  paged.resetPage()
  load()
}

onMounted(load)
</script>

<template>
  <div class="page">
    <div class="page-head">
      <h1 class="page-title">问答日志</h1>
      <span class="page-note">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" aria-hidden="true">
          <circle cx="12" cy="12" r="9" />
          <path d="M12 11v6M12 7.6v.4" />
        </svg>
        一条记录 = 一次回答；ERROR 含用户主动中止
      </span>
    </div>

    <ErrorBanner :message="paged.error.value" @retry="load" />

    <div class="filters">
      <div class="filter-conds">
        <select v-model="filters.refused" aria-label="按拒答筛选" @change="applyFilters">
          <option value="">全部</option>
          <option value="true">仅拒答</option>
          <option value="false">仅未拒答</option>
        </select>
        <input v-model="filters.userId" placeholder="用户 ID" aria-label="用户 ID" />
        <div class="range">
          <input v-model="filters.from" type="date" aria-label="起始日期" />
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M4 12h15M14 7l5 5-5 5" />
          </svg>
          <input v-model="filters.to" type="date" aria-label="结束日期" />
        </div>
      </div>
      <span class="filter-sep" aria-hidden="true" />
      <div class="filter-actions">
        <button class="primary" @click="applyFilters">查询</button>
        <button @click="filters.refused = ''; filters.userId = ''; filters.from = ''; filters.to = ''; applyFilters()">重置</button>
      </div>
    </div>

    <section class="sheet">
      <EmptyState
        v-if="!paged.items.value.length && !paged.loading.value"
        text="没有匹配的日志"
        hint="换个筛选条件或时间范围再试"
      />
      <div v-else class="table-scroll">
        <table class="records compact">
          <thead>
            <tr><th>时间</th><th>用户</th><th>问题</th><th>状态</th><th>拒答</th><th>耗时</th><th>trace</th></tr>
          </thead>
          <tbody>
            <tr v-for="l in paged.items.value" :key="l.logId">
              <td data-label="时间" class="nowrap">{{ formatTime(l.createdAt) }}</td>
              <td data-label="用户" class="nowrap">{{ l.username ?? `uid:${l.userId}` }}</td>
              <td data-label="问题" class="td-wrap">{{ l.question ?? '（提问缺失）' }}</td>
              <td data-label="状态"><span class="tag" :class="STATUS_TAG[l.status] ?? ''">{{ l.status }}</span></td>
              <td data-label="拒答">
                <span v-if="l.refused">是</span>
                <span v-else class="dash">否</span>
              </td>
              <td data-label="耗时" class="nowrap">
                <span v-if="l.latencyMs != null">{{ l.latencyMs }} ms</span>
                <span v-else class="dash">–</span>
              </td>
              <td data-label="trace" class="td-mono">
                <span v-if="l.traceId">{{ l.traceId }}</span>
                <span v-else class="dash">–</span>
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
.range { display: inline-flex; align-items: center; gap: var(--s-2); }
</style>
