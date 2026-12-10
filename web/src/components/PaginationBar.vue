<script setup lang="ts">
import { computed } from 'vue'

const props = defineProps<{ total: number; page: number; size: number }>()
const emit = defineEmits<{ (e: 'change', page: number): void }>()

const totalPages = computed(() => Math.max(1, Math.ceil(props.total / Math.max(1, props.size))))
</script>

<template>
  <div v-if="total > 0" class="pager">
    <span class="muted pager-meta"><span>共 {{ total }} 条</span><span>第 {{ page }}/{{ totalPages }} 页</span></span>
    <div class="pager-btns">
      <button :disabled="page <= 1" @click="emit('change', page - 1)">上一页</button>
      <button :disabled="page >= totalPages" @click="emit('change', page + 1)">下一页</button>
    </div>
  </div>
</template>

<style scoped>
.pager { display: flex; justify-content: space-between; align-items: center; gap: var(--s-3); flex-wrap: wrap; }
.pager-meta { display: inline-flex; flex-wrap: wrap; gap: var(--s-2); }
.pager-btns { display: flex; gap: var(--s-2); }
</style>
