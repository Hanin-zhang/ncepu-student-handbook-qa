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
.empty { padding: 36px 0; text-align: center; }
.empty-text { color: var(--text-2); }
.empty-hint { font-size: 12px; margin-top: 4px; }
</style>
