<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import type { ModelItem } from '@/api/types'

const props = defineProps<{ models: ModelItem[]; current: string | null; disabled?: boolean }>()
const emit = defineEmits<{ (e: 'select', id: string): void }>()

const open = ref(false)
const root = ref<HTMLElement | null>(null)

const currentLabel = computed(() => {
  const hit = props.models.find((m) => m.id === props.current)
  return hit?.displayName ?? props.current ?? '默认模型'
})

function onDocClick(e: MouseEvent) {
  if (root.value && !root.value.contains(e.target as Node)) open.value = false
}
onMounted(() => document.addEventListener('mousedown', onDocClick))
onBeforeUnmount(() => document.removeEventListener('mousedown', onDocClick))

function pick(id: string) {
  open.value = false
  if (id !== props.current) emit('select', id)
}
</script>

<template>
  <div ref="root" class="picker">
    <button class="pill" :disabled="disabled" @click="open = !open">
      <span class="pill-icon">✦</span>
      <span class="pill-text">{{ currentLabel }}</span>
      <span class="pill-caret">⌄</span>
    </button>
    <ul v-if="open" class="menu">
      <li v-for="m in models" :key="m.id" :class="{ active: m.id === current }" @click="pick(m.id)">
        <div class="menu-name">
          {{ m.displayName }}
          <span v-if="m.id === current" class="muted">✓</span>
        </div>
        <div class="muted menu-meta">{{ m.provider || 'provider 未标注' }} · {{ m.id }}</div>
      </li>
      <li v-if="!models.length" class="muted menu-empty">暂无可用模型</li>
    </ul>
  </div>
</template>

<style scoped>
.picker { position: relative; }
.pill {
  display: inline-flex; align-items: center; gap: 6px;
  border-radius: 999px; padding: 4px 12px; font-size: 13px; color: var(--text-2);
  background: transparent; border-color: transparent;
}
.pill:hover:not(:disabled) { background: var(--bg-soft); border-color: var(--border); color: var(--text); }
.pill-icon { color: var(--brand); }
.pill-caret { color: var(--text-3); }
.menu {
  position: absolute; bottom: 36px; left: 0; z-index: 20; min-width: 240px;
  list-style: none; margin: 0; padding: 6px; background: #fff;
  border: 1px solid var(--border); border-radius: var(--radius); box-shadow: var(--shadow);
}
.menu li { padding: 8px 10px; border-radius: var(--radius-sm); cursor: pointer; }
.menu li:hover { background: var(--bg-soft); }
.menu li.active { background: var(--brand-soft); }
.menu-name { font-size: 13px; }
.menu-meta { font-size: 11px; }
.menu-empty { padding: 10px; cursor: default; }
</style>
