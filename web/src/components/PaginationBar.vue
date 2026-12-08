<script setup lang="ts">
import { computed } from 'vue'

const props = defineProps<{ total: number; page: number; size: number }>()
const emit = defineEmits<{ (e: 'change', page: number): void }>()

const totalPages = computed(() => Math.max(1, Math.ceil(props.total / Math.max(1, props.size))))
</script>

<template>
  <div v-if="total > 0" class="pager">
    <span class="muted">共 {{ total }} 条 · 第 {{ page }}/{{ totalPages }} 页</span>
    <div class="pager-btns">
      <button :disabled="page <= 1" @click="emit('change', page - 1)">上一页</button>
      <button :disabled="page >= totalPages" @click="emit('change', page + 1)">下一页</button>
    </div>
  </div>
</template>

<style scoped>
.pager { display: flex; justify-content: space-between; align-items: center; margin-top: 12px; }
.pager-btns { display: flex; gap: 8px; }
</style>
