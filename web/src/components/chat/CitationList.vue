<script setup lang="ts">
import { ref } from 'vue'
import type { Citation } from '@/api/types'

defineProps<{ citations: Citation[] }>()
const expanded = ref(false)
</script>

<template>
  <div v-if="citations.length" class="cites">
    <button class="ghost cites-toggle" :aria-expanded="expanded" @click="expanded = !expanded">
      {{ expanded ? '收起引用' : `引用 ${citations.length} 条` }}
    </button>
    <ul v-if="expanded" class="cites-list">
      <li v-for="c in citations" :key="`${c.docId}-${c.rank}`">
        <div class="cite-head">
          <span class="cite-rank">{{ c.rank }}</span>
          <span class="cite-title">{{ c.title || c.docId }}</span>
          <span v-if="c.clause" class="tag">{{ c.clause }}</span>
        </div>
        <div class="cite-path">{{ c.sectionPath }}</div>
        <p v-if="c.snippet" class="cite-snippet">{{ c.snippet }}</p>
      </li>
    </ul>
  </div>
  <div v-else class="cite-empty">未找到直接依据</div>
</template>

<style scoped>
.cites {
  margin-top: var(--s-3);
  padding-left: var(--s-3);
  border-left: 1px solid var(--rule);
}
.cites-toggle {
  margin-left: calc(-1 * var(--s-2));
  padding: 2px 8px;
  border-color: transparent;
  color: var(--ink-2);
  font-size: var(--fs-12);
}
.cites-list {
  list-style: none;
  margin: var(--s-2) 0 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: var(--s-3);
}
.cite-head { display: flex; align-items: baseline; gap: var(--s-2); flex-wrap: wrap; }
.cite-rank { font-family: var(--font-display); font-size: var(--fs-13); color: var(--moss); }
.cite-title { font-family: var(--font-display); font-size: var(--fs-15); font-weight: 600; color: var(--ink); }
.cite-path { margin-top: 2px; font-size: var(--fs-12); color: var(--ink-2); }
.cite-snippet {
  margin: var(--s-2) 0 0;
  font-size: var(--fs-13);
  line-height: 1.8;
  color: var(--ink-2);
}
.cite-empty { margin-top: var(--s-2); font-size: var(--fs-12); color: var(--ink-2); }
</style>
