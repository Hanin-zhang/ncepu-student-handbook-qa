<script setup lang="ts">
import { onMounted, ref } from 'vue'
import EmptyState from '@/components/EmptyState.vue'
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
      <span class="page-note">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" aria-hidden="true">
          <circle cx="12" cy="12" r="9" />
          <path d="M12 11v6M12 7.6v.4" />
        </svg>
        依赖不可用时仍返回 200，状态为 DEGRADED
      </span>
    </div>

    <div class="filters">
      <div class="filter-conds">
        <label class="check"><input v-model="deep" type="checkbox" @change="load" /> 深度探测（deep）</label>
      </div>
      <span class="filter-sep" aria-hidden="true" />
      <div class="filter-actions">
        <button @click="load" :disabled="loading">{{ loading ? '刷新中…' : '刷新' }}</button>
      </div>
    </div>

    <div v-if="error" class="err">{{ error }}</div>

    <div v-if="health" class="grid">
      <section class="sheet stat" :class="health.java.healthy ? 'up' : 'down'">
        <div class="comp-head">
          <h2>Java 服务</h2>
          <span class="tag" :class="health.java.healthy ? 'ok' : 'err'">{{ health.java.healthy ? '健康' : '异常' }}</span>
        </div>
        <div class="stat-meta">
          <span>版本 {{ health.java.version ?? '-' }}</span>
          <span>{{ health.java.latencyMs ?? '-' }} ms</span>
        </div>
        <div v-if="health.java.error" class="err">错误：{{ health.java.error }}</div>
      </section>

      <section class="sheet stat" :class="health.python.healthy ? 'up' : 'down'">
        <div class="comp-head">
          <h2>Python RAG 服务</h2>
          <span class="tag" :class="health.python.healthy ? 'ok' : 'err'">{{ health.python.healthy ? '健康' : '异常' }}</span>
        </div>
        <div class="stat-meta">
          <span>版本 {{ health.python.version ?? '-' }}</span>
          <span>{{ health.python.latencyMs ?? '-' }} ms</span>
        </div>
        <div v-if="health.python.error" class="err">错误：{{ health.python.error }}</div>
      </section>

      <section class="sheet stat" :class="health.status === 'UP' ? 'up' : 'down'">
        <div class="comp-head">
          <h2>整体状态</h2>
          <span class="tag" :class="health.status === 'UP' ? 'ok' : 'warn'">{{ health.status }}</span>
        </div>
        <div class="stat-meta">
          <span>Java 自身：{{ self?.status ?? '-' }}（{{ self?.version ?? '-' }}）</span>
        </div>
      </section>
    </div>

    <section class="sheet deps">
      <div class="sheet-head">
        <strong>依赖明细</strong>
      </div>
      <EmptyState
        v-if="!health?.dependencies.length"
        text="暂无依赖明细"
        hint="Python 侧尚未上报依赖（HealthCheck 未实现探活），Qdrant / LLM 细粒度状态暂不可见"
      />
      <div v-else class="table-scroll">
        <table class="records">
          <thead><tr><th>依赖</th><th>状态</th><th>详情</th><th>耗时</th></tr></thead>
          <tbody>
            <tr v-for="d in health.dependencies" :key="d.name">
              <td data-label="依赖">{{ d.name }}</td>
              <td data-label="状态"><span class="tag" :class="d.healthy ? 'ok' : 'err'">{{ d.healthy ? '健康' : '异常' }}</span></td>
              <td data-label="详情" class="td-wrap">{{ d.detail ?? '-' }}</td>
              <td data-label="耗时" class="nowrap">{{ d.latencyMs != null ? `${d.latencyMs} ms` : '-' }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>
  </div>
</template>

<style scoped>
.grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(240px, 1fr)); gap: var(--s-3); margin-bottom: var(--s-4); }
.stat { position: relative; padding: var(--s-4); }
.stat::before {
  content: '';
  position: absolute;
  inset: 0 auto 0 0;
  width: 3px;
  background: var(--ok);
}
.stat.down::before { background: var(--danger); }
.comp-head { display: flex; align-items: center; justify-content: space-between; gap: var(--s-3); margin-bottom: var(--s-2); }
.comp-head h2 { margin: 0; font-family: var(--font-display); font-size: var(--fs-15); font-weight: 600; }
.stat-meta { display: flex; flex-wrap: wrap; gap: var(--s-3); font-size: var(--fs-13); color: var(--ink-2); }
.dep-empty { padding: var(--s-4); font-size: var(--fs-13); color: var(--ink-2); }
.err { margin-top: var(--s-1); color: var(--danger); font-size: var(--fs-13); }
</style>
