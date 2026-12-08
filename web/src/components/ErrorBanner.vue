<script setup lang="ts">
defineProps<{ message: string | null }>()
const emit = defineEmits<{ (e: 'retry'): void }>()
</script>

<template>
  <div v-if="message" class="banner">
    <span>{{ message }}</span>
    <button class="ghost" @click="emit('retry')">重试</button>
  </div>
</template>

<style scoped>
.banner {
  display: flex; justify-content: space-between; align-items: center; gap: 12px;
  padding: 8px 12px; margin-bottom: 12px;
  border: 1px solid #f5c2bd; background: var(--danger-soft); color: var(--danger);
  border-radius: var(--radius-sm);
}
</style>
