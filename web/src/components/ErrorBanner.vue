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
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: var(--s-3);
  padding: var(--s-2) var(--s-3);
  margin-bottom: var(--s-4);
  border: 1px solid color-mix(in srgb, var(--danger) 30%, var(--rule));
  border-left-width: 3px;
  border-radius: var(--r-1);
  background: var(--danger-soft);
  color: var(--danger);
  font-size: var(--fs-13);
}
</style>
