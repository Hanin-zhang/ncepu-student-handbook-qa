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
    <button class="trigger" :disabled="disabled" :aria-expanded="open" @click="open = !open">
      <span class="dot" aria-hidden="true" />
      <span class="label">{{ currentLabel }}</span>
      <svg class="caret" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" aria-hidden="true">
        <path d="M6 9l6 6 6-6" />
      </svg>
    </button>
    <ul v-if="open" class="menu">
      <li v-for="m in models" :key="m.id" :class="{ active: m.id === current }" @click="pick(m.id)">
        <div class="menu-name">
          <span>{{ m.displayName }}</span>
          <span v-if="m.id === current" class="check" aria-hidden="true">✓</span>
        </div>
        <div class="menu-meta">
          <span>{{ m.provider || 'provider 未标注' }}</span>
          <span>{{ m.id }}</span>
        </div>
      </li>
      <li v-if="!models.length" class="menu-empty">暂无可用模型</li>
    </ul>
  </div>
</template>

<style scoped>
.picker { position: relative; }
.trigger {
  display: inline-flex;
  align-items: center;
  gap: var(--s-2);
  padding: 4px 8px;
  border-color: transparent;
  background: transparent;
  color: var(--ink-2);
  font-size: var(--fs-12);
}
.trigger:hover:not(:disabled) {
  background: color-mix(in srgb, var(--ink) 5%, transparent);
  border-color: transparent;
  color: var(--ink);
}
.dot { width: 6px; height: 6px; flex: 0 0 6px; border-radius: 50%; background: var(--moss); }
.caret { width: 12px; height: 12px; opacity: 0.6; }

.menu {
  position: absolute;
  bottom: calc(100% + var(--s-2));
  left: 0;
  z-index: 20;
  min-width: 240px;
  margin: 0;
  padding: var(--s-1);
  list-style: none;
  background: var(--surface);
  border: 1px solid var(--rule);
  border-radius: var(--r-2);
  box-shadow: var(--e-2);
}
.menu li { padding: var(--s-2); border-radius: var(--r-1); cursor: pointer; }
.menu li:hover { background: color-mix(in srgb, var(--ink) 5%, transparent); }
.menu li.active { background: var(--brand-soft); }
.menu-name {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--s-2);
  font-size: var(--fs-13);
}
.check { color: var(--moss); }
.menu-meta { display: flex; flex-direction: column; font-size: var(--fs-12); color: var(--ink-2); }
.menu-empty { cursor: default; color: var(--ink-2); font-size: var(--fs-12); }
</style>
