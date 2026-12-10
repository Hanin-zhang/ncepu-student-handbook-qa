<script setup lang="ts">
import { computed } from 'vue'

const props = defineProps<{ total: number; page: number; size: number }>()
const emit = defineEmits<{
  (e: 'change', page: number): void
  (e: 'size-change', size: number): void
}>()

/** 后端限制 size 必须在 1~100 之间。 */
const SIZE_OPTIONS = [10, 20, 50, 100]

const totalPages = computed(() => Math.max(1, Math.ceil(props.total / Math.max(1, props.size))))

function onSize(e: Event) {
  const next = Number((e.target as HTMLSelectElement).value)
  if (next && next !== props.size) emit('size-change', next)
}
</script>

<template>
  <div v-if="total > 0" class="pager">
    <label class="pager-size">
      <span>每页</span>
      <select :value="size" aria-label="每页条数" @change="onSize">
        <option v-for="n in SIZE_OPTIONS" :key="n" :value="n">{{ n }}</option>
      </select>
      <span>条</span>
    </label>

    <div class="pager-right">
      <div class="pager-btns">
        <button :disabled="page <= 1" @click="emit('change', page - 1)">上一页</button>
        <button :disabled="page >= totalPages" @click="emit('change', page + 1)">下一页</button>
      </div>
      <span class="muted pager-meta"><span>共 {{ total }} 条</span><span>第 {{ page }}/{{ totalPages }} 页</span></span>
    </div>
  </div>
</template>

<style scoped>
.pager {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--s-3);
  flex-wrap: wrap;
}
.pager-size {
  display: inline-flex;
  align-items: center;
  gap: var(--s-2);
  color: var(--ink-2);
  font-size: var(--fs-12);
}
.pager-size select { min-height: 30px; padding: 2px 6px; font-size: var(--fs-12); }
.pager-right { display: flex; align-items: center; gap: var(--s-3); margin-left: auto; flex-wrap: wrap; }
.pager-btns { display: flex; gap: var(--s-2); }
.pager-meta { display: inline-flex; flex-wrap: wrap; gap: var(--s-2); font-size: var(--fs-12); }

@media (max-width: 767px) {
  .pager-right { width: 100%; justify-content: space-between; }
  .pager-size select { min-height: 44px; }
}
</style>
