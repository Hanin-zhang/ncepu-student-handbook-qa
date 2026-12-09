<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ApiError, request } from '@/api/client'
import type { AggregateHealth, SelfHealth } from '@/api/types'

const health = ref<AggregateHealth | null>(null)
const self = ref<SelfHealth | null>(null)
const deep = ref(true)
const loading = ref(false)
const error = ref<string | null>(null)

async function load() {
  loading.value = true
  error.value = null
  try {
    const [s, a] = await Promise.all([
      request<SelfHealth>('/api/health'),
      request<AggregateHealth>('/api/admin/health', { query: { deep: deep.value } })
    ])
    self.value = s
    health.value = a
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : '健康检查失败'
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<template>
  <div class="page">
    <div class="page-head">
      <h1 class="page-title">系统健康</h1>
      <span class="page-sub">依赖不可用时仍返回 200，状态为 DEGRADED</span>
    </div>

    <div class="toolbar">
      <label class="check"><input v-model="deep" type="checkbox" @change="load" /> 深度探测（deep）</label>
      <button @click="load" :disabled="loading">{{ loading ? '刷新中…' : '刷新' }}</button>
    </div>

    <div v-if="error" class="err">{{ error }}</div>

    <div v-if="health" class="grid">
      <div class="card">
        <div class="comp-head">
          <strong>Java 服务</strong>
          <span class="tag" :class="health.java.healthy ? 'ok' : 'err'">{{ health.java.healthy ? '健康' : '异常' }}</span>
        </div>
        <div class="muted">版本 {{ health.java.version ?? '-' }} · {{ health.java.latencyMs ?? '-' }} ms</div>
        <div v-if="health.java.error" class="err">错误：{{ health.java.error }}</div>
      </div>

      <div class="card">
        <div class="comp-head">
          <strong>Python RAG 服务</strong>
          <span class="tag" :class="health.python.healthy ? 'ok' : 'err'">{{ health.python.healthy ? '健康' : '异常' }}</span>
        </div>
        <div class="muted">版本 {{ health.python.version ?? '-' }} · {{ health.python.latencyMs ?? '-' }} ms</div>
        <div v-if="health.python.error" class="err">错误：{{ health.python.error }}</div>
      </div>

      <div class="card">
        <div class="comp-head">
          <strong>整体状态</strong>
          <span class="tag" :class="health.status === 'UP' ? 'ok' : 'warn'">{{ health.status }}</span>
        </div>
        <div class="muted">Java 自身：{{ self?.status ?? '-' }}（{{ self?.version ?? '-' }}）</div>
      </div>
    </div>

    <div class="card deps">
      <strong>依赖明细</strong>
      <div v-if="!health?.dependencies.length" class="muted dep-empty">
        Python 侧尚未上报依赖（HealthCheck 未实现探活），Qdrant / LLM 细粒度状态暂不可见。
      </div>
      <table v-else>
        <thead><tr><th>依赖</th><th>状态</th><th>详情</th><th>耗时</th></tr></thead>
        <tbody>
          <tr v-for="d in health.dependencies" :key="d.name">
            <td>{{ d.name }}</td>
            <td><span class="tag" :class="d.healthy ? 'ok' : 'err'">{{ d.healthy ? '健康' : '异常' }}</span></td>
            <td class="td-wrap">{{ d.detail ?? '-' }}</td>
            <td class="nowrap">{{ d.latencyMs != null ? `${d.latencyMs} ms` : '-' }}</td>
          </tr>
        </tbody>
      </table>
    </div>
  </div>
</template>

<style scoped>
.grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 12px; margin-bottom: 12px; }
.comp-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 6px; }
.err { color: var(--danger); font-size: 13px; margin-top: 4px; }
.deps { margin-top: 4px; }
.dep-empty { margin-top: 8px; font-size: 13px; }
.check { display: flex; align-items: center; gap: 4px; font-size: 13px; color: var(--text-2); }
</style>
