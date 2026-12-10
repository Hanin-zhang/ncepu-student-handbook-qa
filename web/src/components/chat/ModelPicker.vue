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
    <button class="trigger" :disabled="disabled" :aria-expanded="open" aria-haspopup="listbox" @click="open = !open">
      <span class="label">{{ currentLabel }}</span>
      <svg class="caret" :class="{ open }" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" aria-hidden="true">
        <path d="M6 9l6 6 6-6" />
      </svg>
    </button>
    <ul v-if="open" class="menu" role="listbox">
      <li
        v-for="m in models"
        :key="m.id"
        role="option"
        :aria-selected="m.id === current"
        :class="{ active: m.id === current }"
        @click="pick(m.id)"
      >
        <span class="menu-name">{{ m.displayName }}</span>
        <svg v-if="m.id === current" class="check" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M5 12.5l4.5 4.5L19 7.5" />
        </svg>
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
  gap: var(--s-1);
  min-height: 30px;
  padding: 2px 8px;
  border-color: transparent;
  background: transparent;
  color: var(--ink-2);
  font-size: var(--fs-13);
}
.trigger:hover:not(:disabled) {
  background: color-mix(in srgb, var(--ink) 5%, transparent);
  border-color: transparent;
  color: var(--ink);
}
.label { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; max-width: 180px; }
.caret { width: 12px; height: 12px; flex: 0 0 12px; opacity: 0.55; transition: transform 160ms ease; }
.caret.open { transform: rotate(180deg); }

.menu {
  position: absolute;
  bottom: calc(100% + var(--s-2));
  right: 0;
  z-index: 20;
  min-width: 190px;
  margin: 0;
  padding: var(--s-1);
  list-style: none;
  background: var(--surface);
  border: 1px solid var(--rule);
  border-radius: var(--r-3);
  box-shadow: var(--e-3);
}
.menu li {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--s-3);
  min-height: 34px;
  padding: 0 var(--s-2);
  border-radius: var(--r-1);
  font-size: var(--fs-13);
  color: var(--ink-2);
  cursor: pointer;
}
.menu li:hover { background: color-mix(in srgb, var(--ink) 5%, transparent); color: var(--ink); }
.menu li.active { color: var(--ink); font-weight: 600; }
.menu-name { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.check { width: 14px; height: 14px; flex: 0 0 14px; color: var(--moss); }
.menu-empty { cursor: default; color: var(--ink-2); font-size: var(--fs-12); }

@media (max-width: 767px) {
  .trigger { min-height: 40px; }
  .menu li { min-height: 44px; }
}

@media (prefers-reduced-motion: reduce) {
  .caret { transition: none; }
}
</style>
