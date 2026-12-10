<script setup lang="ts">
defineProps<{ text: string; hint?: string }>()
</script>

<template>
  <div class="empty">
    <div class="empty-text">{{ text }}</div>
    <div v-if="hint" class="muted empty-hint">{{ hint }}</div>
  </div>
</template>

<style scoped>
.empty { padding: var(--s-8) var(--s-4); text-align: center; }
.empty-text { color: var(--ink-2); font-size: var(--fs-13); }
.empty-hint { margin-top: var(--s-1); font-size: var(--fs-12); }
</style>
