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

    <div class="toolbar">
      <select v-model="filters.action" @change="applyFilters">
        <option value="">全部动作</option>
        <option v-for="a in ACTIONS" :key="a" :value="a">{{ a }}</option>
      </select>
      <input v-model="filters.userId" placeholder="操作人 ID" style="width: 120px" />
      <input v-model="filters.from" type="date" />
      <span class="muted">至</span>
      <input v-model="filters.to" type="date" />
      <button class="primary" @click="applyFilters">查询</button>
    </div>

    <div class="card">
      <EmptyState v-if="!paged.items.value.length && !paged.loading.value" text="没有审计记录" />
      <table v-else>
        <thead>
          <tr><th>时间</th><th>动作</th><th>结果</th><th>操作人</th><th>资源</th><th>detail</th><th>trace</th></tr>
        </thead>
        <tbody>
          <tr v-for="a in paged.items.value" :key="a.id">
            <td class="nowrap">{{ formatTime(a.createdAt) }}</td>
            <td><span class="tag">{{ a.action }}</span></td>
            <td><span class="tag" :class="a.result === 'SUCCESS' ? 'ok' : 'err'">{{ a.result }}</span></td>
            <td>{{ a.operatorId ?? '-' }}</td>
            <td class="td-mono">{{ a.resourceType ? `${a.resourceType}#${a.resourceId ?? ''}` : '-' }}</td>
            <td class="td-wrap td-mono">{{ detailText(a.detail) }}</td>
            <td class="td-mono">{{ a.traceId ?? '-' }}</td>
          </tr>
        </tbody>
      </table>
      <PaginationBar :total="paged.total.value" :page="paged.page.value" :size="paged.size.value"
        @change="(p) => { paged.page.value = p; load() }" />
    </div>
  </div>
</template>
