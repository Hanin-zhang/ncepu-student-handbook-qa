<script setup lang="ts">
import { onMounted, ref } from 'vue'
import type { DocumentItem } from '@/api/types'

const props = defineProps<{ document: DocumentItem }>()
const emit = defineEmits<{ cancel: []; confirm: [] }>()
const modal = ref<HTMLDialogElement | null>(null)
const cleanup = props.document.status === 'CLEANUP_FAILED'
const retry = props.document.status === 'DELETE_FAILED'

onMounted(() => modal.value?.showModal())

function close(confirm: boolean) {
  modal.value?.close()
  if (confirm) emit('confirm')
  else emit('cancel')
}
</script>

<template>
  <dialog ref="modal" class="delete-dialog" aria-labelledby="delete-title" aria-describedby="delete-warning"
          @cancel.prevent="close(false)">
    <div class="heading">
      <span class="seal" aria-hidden="true">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round">
          <path d="M3 6h18m-12 0V3h6v3M5 6l1 14a1 1 0 0 0 1 1h10a1 1 0 0 0 1-1l1-14M10 10v7m4-7v7" />
        </svg>
      </span>
      <h2 id="delete-title">{{ cleanup ? '清理未完成的入库资源？' : retry ? '重新删除这份文档？' : '删除这份文档？' }}</h2>
    </div>
    <div class="file">
      <strong>{{ document.fileName }}</strong>
      <span>版本 {{ document.version }}<i />{{ document.chunkCount ?? 0 }} 个分块</span>
    </div>
    <p v-if="retry || cleanup" class="reason">{{ document.errorMessage || '上次删除未完成，将继续清理剩余数据。' }}</p>
    <p id="delete-warning">
      原文件和检索向量将被永久清除，<b>无法恢复</b>。<br />历史问答及引用会保留。
    </p>
    <footer>
      <button autofocus @click="close(false)">取消</button>
      <button class="confirm-delete" @click="close(true)">{{ cleanup ? '确认清理' : retry ? '确认重新删除' : '确认删除' }}</button>
    </footer>
  </dialog>
</template>

<style scoped>
.delete-dialog {
  width: min(420px, calc(100vw - 32px));
  margin: auto;
  padding: var(--s-6);
  color: var(--ink);
  background: var(--surface);
  border: 1px solid var(--rule);
  border-radius: var(--r-3);
  box-shadow: var(--e-3);
}
.delete-dialog::backdrop { background: rgb(24 33 26 / 35%); backdrop-filter: blur(4px); }
.heading, footer, .file span { display: flex; align-items: center; gap: var(--s-3); }
.seal { display: grid; place-items: center; width: 40px; height: 40px; background: var(--danger-soft); color: var(--danger); border-radius: 50%; }
.seal svg { width: 21px; }
h2 { margin: 0; font: 600 var(--fs-20) var(--font-display); }
.file { margin: 20px 0 14px; background: var(--brand-soft); border-radius: var(--r-2); padding: 12px 16px; }
.file strong { color: var(--moss); font-size: var(--fs-15); overflow-wrap: anywhere; }
.file span { color: var(--ink-2); font-size: var(--fs-12); margin-top: 3px; gap: 8px; }
.file i { width: 3px; height: 3px; background: currentColor; border-radius: 50%; }
p { margin: 6px 0 0; font-size: var(--fs-13); line-height: 1.8; color: var(--ink-2); }
b, .reason { color: var(--danger); font-weight: 500; }
footer { margin-top: var(--s-6); justify-content: flex-end; }
.delete-dialog footer button { min-width: 80px; min-height: 40px; border-radius: var(--r-2); }
.delete-dialog footer .confirm-delete { background: var(--danger); color: white; border-color: transparent; padding-inline: 20px; }
.delete-dialog footer .confirm-delete:hover:not(:disabled) { color: white; background: color-mix(in srgb, var(--danger) 86%, black); border-color: transparent; }
@media (prefers-reduced-motion: no-preference) {
  .delete-dialog[open] { animation: enter 210ms cubic-bezier(.16,1,.3,1); }
  .delete-dialog[open]::backdrop { animation: veil 180ms ease-out; }
}
@keyframes enter { from { opacity: 0; transform: translateY(10px) scale(.98); } }
@keyframes veil { from { opacity: 0; } }
@media (max-width: 480px) {
  .delete-dialog { padding: 20px; }
  footer button { flex: 1; }
}
</style>
