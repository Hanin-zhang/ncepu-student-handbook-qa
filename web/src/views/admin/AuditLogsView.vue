<script setup lang="ts">
import { onMounted, reactive } from 'vue'
import PaginationBar from '@/components/PaginationBar.vue'
import EmptyState from '@/components/EmptyState.vue'
import ErrorBanner from '@/components/ErrorBanner.vue'
import { request } from '@/api/client'
import { usePaged } from '@/utils/usePaged'
import { formatTime } from '@/utils/format'
import type { AuditLogItem, PageResult } from '@/api/types'

const paged = usePaged<AuditLogItem>()
const filters = reactive({ action: '', userId: '', from: '', to: '' })
const ACTIONS = ['LOGIN', 'LOGIN_FAIL', 'PROFILE_UPDATE', 'CHAT_FINISH_FAIL', 'ANSWER_REVIEW', 'DOC_DELETE']

function load() {
  return paged.run(() =>
    request<PageResult<AuditLogItem>>('/api/admin/audit-logs', {
      query: {
        page: paged.page.value,
        size: paged.size.value,
        action: filters.action || undefined,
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

function detailText(d: AuditLogItem['detail']): string {
  if (d === null || d === undefined) return '-'
  return typeof d === 'string' ? d : JSON.stringify(d)
}

onMounted(load)
</script>

<template>
  <div class="page">
    <div class="page-head">
      <h1 class="page-title">审计日志</h1>
      <span class="page-note">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" aria-hidden="true">
          <circle cx="12" cy="12" r="9" />
          <path d="M12 11v6M12 7.6v.4" />
        </svg>
        detail 为已解析对象；ip / userAgent 当前恒为空
      </span>
    </div>

    <ErrorBanner :message="paged.error.value" @retry="load" />

    <div class="filters">
      <div class="filter-conds">
        <select v-model="filters.action" aria-label="按动作筛选" @change="applyFilters">
          <option value="">全部动作</option>
          <option v-for="a in ACTIONS" :key="a" :value="a">{{ a }}</option>
        </select>
        <input v-model="filters.userId" placeholder="操作人 ID" aria-label="操作人 ID" />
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
        <button @click="filters.action = ''; filters.userId = ''; filters.from = ''; filters.to = ''; applyFilters()">重置</button>
      </div>
    </div>

    <section class="sheet">
      <EmptyState
        v-if="!paged.items.value.length && !paged.loading.value"
        text="没有匹配的审计记录"
        hint="换个动作或时间范围再试"
      />
      <div v-else class="table-scroll">
        <table class="records compact">
          <thead>
            <tr><th>时间</th><th>动作</th><th>结果</th><th>操作人</th><th>资源</th><th>detail</th><th>trace</th></tr>
          </thead>
          <tbody>
            <tr v-for="a in paged.items.value" :key="a.id">
              <td data-label="时间" class="nowrap">{{ formatTime(a.createdAt) }}</td>
              <td data-label="动作"><span class="tag">{{ a.action }}</span></td>
              <td data-label="结果"><span class="tag" :class="a.result === 'SUCCESS' ? 'ok' : 'err'">{{ a.result }}</span></td>
              <td data-label="操作人" class="nowrap">
                <span v-if="a.operatorId != null">#{{ a.operatorId }}</span>
                <span v-else class="dash">–</span>
              </td>
              <td data-label="资源" class="td-mono">
                <span v-if="a.resourceType">{{ a.resourceType }}#{{ a.resourceId ?? '' }}</span>
                <span v-else class="dash">–</span>
              </td>
              <td data-label="detail" class="td-wrap td-mono">
                <span v-if="a.detail !== null && a.detail !== undefined">{{ detailText(a.detail) }}</span>
                <span v-else class="dash">–</span>
              </td>
              <td data-label="trace" class="td-mono">
                <span v-if="a.traceId">{{ a.traceId }}</span>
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
