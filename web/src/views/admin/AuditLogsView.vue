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
const ACTIONS = ['LOGIN', 'LOGIN_FAIL', 'PROFILE_UPDATE', 'CHAT_FINISH_FAIL']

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
      <span class="page-sub">detail 为已解析对象；ip / userAgent 当前恒为空</span>
    </div>

    <ErrorBanner :message="paged.error.value" @retry="load" />

    <div class="filters">
      <select v-model="filters.action" @change="applyFilters">
        <option value="">全部动作</option>
        <option v-for="a in ACTIONS" :key="a" :value="a">{{ a }}</option>
      </select>
      <input v-model="filters.userId" placeholder="操作人 ID" aria-label="操作人 ID" />
      <div class="range">
        <input v-model="filters.from" type="date" aria-label="起始日期" />
        <span class="muted">至</span>
        <input v-model="filters.to" type="date" aria-label="结束日期" />
      </div>
      <button class="primary" @click="applyFilters">查询</button>
    </div>

    <section class="sheet">
      <EmptyState v-if="!paged.items.value.length && !paged.loading.value" text="没有审计记录" />
      <div v-else class="table-scroll">
        <table class="records">
          <thead>
            <tr><th>时间</th><th>动作</th><th>结果</th><th>操作人</th><th>资源</th><th>detail</th><th>trace</th></tr>
          </thead>
          <tbody>
            <tr v-for="a in paged.items.value" :key="a.id">
              <td data-label="时间" class="nowrap">{{ formatTime(a.createdAt) }}</td>
              <td data-label="动作"><span class="tag">{{ a.action }}</span></td>
              <td data-label="结果"><span class="tag" :class="a.result === 'SUCCESS' ? 'ok' : 'err'">{{ a.result }}</span></td>
              <td data-label="操作人">{{ a.operatorId ?? '-' }}</td>
              <td data-label="资源" class="td-mono">{{ a.resourceType ? `${a.resourceType}#${a.resourceId ?? ''}` : '-' }}</td>
              <td data-label="detail" class="td-wrap td-mono">{{ detailText(a.detail) }}</td>
              <td data-label="trace" class="td-mono">{{ a.traceId ?? '-' }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <div class="sheet-foot">
        <PaginationBar :total="paged.total.value" :page="paged.page.value" :size="paged.size.value"
          @change="(p) => { paged.page.value = p; load() }" />
      </div>
    </section>
  </div>
</template>

<style scoped>
.range { display: inline-flex; align-items: center; gap: var(--s-2); }
</style>
