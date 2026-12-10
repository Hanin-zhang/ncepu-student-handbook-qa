<script setup lang="ts">
defineProps<{ text: string; hint?: string }>()
</script>

<template>
  <div class="empty">
    <svg
      class="empty-icon"
      viewBox="0 0 48 48"
      fill="none"
      stroke="currentColor"
      stroke-width="1.4"
      stroke-linecap="round"
      stroke-linejoin="round"
      aria-hidden="true"
    >
      <path d="M11 12h26v22H11z" />
      <path d="M17 20h14M17 26h9" opacity="0.5" />
      <path d="M6 41c9 2.4 27 2.4 36 0" opacity="0.7" />
    </svg>
    <div class="empty-text">{{ text }}</div>
    <div v-if="hint" class="empty-hint">{{ hint }}</div>
    <slot />
  </div>
</template>

<style scoped>
.empty { padding: var(--s-12) var(--s-4) var(--s-8); text-align: center; }
.empty-icon {
  display: block;
  width: 40px;
  height: 40px;
  margin: 0 auto var(--s-3);
  color: color-mix(in srgb, var(--ink-2) 60%, var(--surface));
}
.empty-text { color: var(--ink); font-size: var(--fs-13); }
.empty-hint { margin-top: var(--s-1); color: var(--ink-2); font-size: var(--fs-12); }
</style>
