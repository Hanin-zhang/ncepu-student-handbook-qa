<script setup lang="ts">
import { ref } from 'vue'
import type { Citation } from '@/api/types'

defineProps<{ citations: Citation[] }>()
const expanded = ref(false)
</script>

<template>
  <div v-if="citations.length" class="cites">
    <button class="ghost cites-toggle" @click="expanded = !expanded">
      {{ expanded ? '收起引用' : `引用 ${citations.length} 条` }}
    </button>
    <ul v-if="expanded" class="cites-list">
      <li v-for="c in citations" :key="`${c.docId}-${c.rank}`">
        <div class="cite-head">
          <span class="tag brand">{{ c.rank }}</span>
          <span class="cite-title">{{ c.title || c.docId }}</span>
          <span v-if="c.clause" class="tag">{{ c.clause }}</span>
        </div>
        <div class="cite-path muted">{{ c.sectionPath }}</div>
        <div v-if="c.snippet" class="cite-snippet">{{ c.snippet }}</div>
      </li>
    </ul>
  </div>
  <div v-else class="cite-empty muted">未找到直接依据</div>
</template>

<style scoped>
.cites { margin-top: 10px; }
.cites-toggle { padding: 2px 8px; font-size: 12px; color: var(--text-2); border-color: var(--border); }
.cites-list { list-style: none; padding: 0; margin: 8px 0 0; display: flex; flex-direction: column; gap: 8px; }
.cites-list li { border: 1px solid var(--border); border-radius: var(--radius-sm); padding: 8px 10px; background: var(--bg-soft); }
.cite-head { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.cite-title { font-weight: 500; }
.cite-path { font-size: 12px; margin-top: 2px; }
.cite-snippet { margin-top: 6px; font-size: 13px; color: var(--text-2); white-space: pre-wrap; }
.cite-empty { margin-top: 8px; font-size: 12px; }
</style>
