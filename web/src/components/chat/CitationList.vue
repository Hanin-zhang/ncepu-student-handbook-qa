<script setup lang="ts">
import { reactive, ref, watch } from 'vue'
import ChunkText from '@/components/ChunkText.vue'
import type { Citation } from '@/api/types'
import { webSource } from '@/api/webPolicy'

const props = defineProps<{ citations: Citation[]; review?: string }>()
const expanded = ref(!!props.review)
const opened = reactive(new Set<number>())
const sources = reactive(new Map<string, string | null>())

async function readSource(id: string) {
  sources.set(id, null)
  try {
    sources.set(id, await webSource(id))
  } catch {
    sources.set(id, '')
  }
}

// 同一条回答里可能多次引用同一网页。展开时只请求一次，个别失效的链接不影响其他引用。
watch(() => expanded.value ? props.citations.map(c => c.docId) : [], ids => {
  for (const id of ids) {
    if (id?.startsWith('web-') && !sources.has(id)) void readSource(id)
  }
}, { immediate: true })
</script>

<template>
  <div v-if="citations.length" class="cites" :class="{ open: expanded }">
    <button class="ghost cites-toggle" :aria-expanded="expanded" @click="expanded = !expanded">
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <path d="M7 4h10v16l-5-4-5 4z" />
      </svg>
      <span>{{ expanded ? '收起引用' : `引用 ${citations.length} 条` }}</span>
    </button>
    <ol v-if="expanded" class="cites-list">
      <li v-for="c in citations" :key="`${c.docId}-${c.rank}`">
        <div class="cite-head">
          <span class="cite-rank">{{ c.rank }}</span>
          <span class="cite-title">{{ c.title || c.docId }}</span>
          <span v-if="c.clause" class="tag">{{ c.clause }}</span>
        </div>
        <div class="cite-path">{{ c.sectionPath }}</div>
        <p v-if="c.snippet" class="cite-snippet">{{ c.snippet }}</p>
        <div class="cite-src">
          <span v-if="c.source">{{ c.source }}</span>
          <span v-if="c.version">{{ c.version }}</span>
          <a v-if="sources.get(c.docId)" :href="sources.get(c.docId) || undefined"
             target="_blank" rel="noopener noreferrer">查看官网原文 <span aria-hidden="true">↗</span></a>
          <button v-else-if="sources.get(c.docId) === ''" class="ghost" @click="readSource(c.docId)">重新加载官网链接</button>
          <span v-else-if="sources.has(c.docId)">正在读取官网来源…</span>
          <button v-if="review" class="ghost" :aria-expanded="opened.has(c.rank)"
                  @click="opened.has(c.rank) ? opened.delete(c.rank) : opened.add(c.rank)">
            {{ opened.has(c.rank) ? '收起正文' : '查看原始分块' }} · #{{ c.chunkIndex }}
          </button>
        </div>
        <ChunkText v-if="review && opened.has(c.rank)" :doc-id="c.docId" :index="c.chunkIndex" :review="review" />
      </li>
    </ol>
  </div>
  <div v-else class="cite-empty">未找到直接依据</div>
</template>

<style scoped>
/* 引用使用浅绿色底，与回答正文区分。 */
.cites {
  margin-top: var(--s-4);
  padding: 4px 14px;
  background: #f1f5ed;
  border-radius: 12px;
  overflow-wrap: anywhere;
  width: fit-content;
  max-width: 100%;
}
.cites.open {
  width: 100%;
  padding: 10px 16px;
  border: 1px solid #dbe6d8;
}
.cites-toggle {
  display: inline-flex;
  align-items: center;
  gap: var(--s-1);
  min-height: 26px;
  margin-left: calc(-1 * var(--s-2));
  padding: 2px 8px;
  color: var(--moss);
  font-size: var(--fs-13);
}
.cites-toggle svg { width: 13px; height: 13px; flex: 0 0 13px; color: var(--moss); }

.cites-list {
  list-style: none;
  margin: var(--s-2) 0 0;
  padding: 0;
}
.cites-list li { padding: var(--s-3) 0; }
.cites-list li:first-child { padding-top: var(--s-1); }
.cites-list li + li { border-top: 1px solid color-mix(in srgb, var(--rule) 55%, transparent); }

.cites-list li { overflow-wrap: anywhere; }
.cite-head { display: grid; grid-template-columns: auto minmax(0, 1fr) auto; align-items: baseline; gap: var(--s-2); }
@media (max-width: 560px) {
  .cite-head { grid-template-columns: auto minmax(0, 1fr); }
  .cite-head .tag { grid-column: 2; justify-self: start; }
  .cites.open { padding: 8px 12px; }
}
.cite-rank {
  font-family: var(--font-display);
  font-size: var(--fs-13);
  font-weight: 600;
  color: var(--moss);
}
.cite-title {
  font-family: var(--font-display);
  font-size: var(--fs-15);
  font-weight: 600;
  line-height: 1.5;
  color: var(--ink);
}
.cite-path { margin-top: 2px; font-size: var(--fs-12); line-height: 1.6; color: var(--ink-2); }
.cite-snippet {
  margin: var(--s-2) 0 0;
  font-size: 14px;
  line-height: 1.85;
  color: color-mix(in srgb, var(--ink) 78%, var(--surface));
}
.cite-src {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--s-3);
  margin-top: var(--s-2);
  font-size: var(--fs-12);
  color: color-mix(in srgb, var(--ink-2) 80%, var(--surface));
}
.cite-src a { color: var(--moss); font-weight: 500; }
.cite-src a:hover { text-decoration: underline; text-underline-offset: 3px; }
.cite-src button.ghost { padding: 0; font-size: inherit; min-height: 26px; }

.cite-empty {
  margin-top: var(--s-3);
  padding-left: var(--s-3);
  border-left: 2px solid color-mix(in srgb, var(--rule) 70%, transparent);
  font-size: var(--fs-12);
  color: var(--ink-2);
}
</style>
