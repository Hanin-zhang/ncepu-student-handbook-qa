<script setup lang="ts">
import { nextTick, ref } from 'vue'
import { relativeTime } from '@/utils/format'
import type { SessionItem } from '@/api/types'

defineProps<{ sessions: SessionItem[]; activeId: string | null; loading: boolean }>()
const emit = defineEmits<{
  (e: 'select', id: string): void
  (e: 'create'): void
  (e: 'remove', id: string): void
  (e: 'rename', id: string, title: string): void
}>()

const editingId = ref<string | null>(null)
const draft = ref('')
const inputRef = ref<HTMLInputElement | null>(null)

async function startRename(s: SessionItem) {
  editingId.value = s.sessionId
  draft.value = s.title || ''
  await nextTick()
  inputRef.value?.focus()
  inputRef.value?.select()
}

function commitRename() {
  const id = editingId.value
  if (!id) return
  const title = draft.value.trim()
  editingId.value = null
  if (title) emit('rename', id, title)
}

function cancelRename() {
  editingId.value = null
}
</script>

<template>
  <aside class="side">
    <div class="brand">
      <span class="brand-mark" aria-hidden="true">册</span>
      <span class="brand-text">
        <span class="brand-name">华电手册</span>
        <span class="brand-sub">学生手册问答</span>
      </span>
    </div>

    <button class="primary new-btn" @click="emit('create')">
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
        <path d="M12 5v14M5 12h14" />
      </svg>
      <span>新对话</span>
    </button>

    <div v-if="loading" class="side-tip">加载中…</div>
    <div v-else-if="!sessions.length" class="side-tip">还没有会话，提问会自动创建。</div>

    <ul v-else class="list">
      <li
        v-for="s in sessions"
        :key="s.sessionId"
        :class="{ active: s.sessionId === activeId }"
        @click="emit('select', s.sessionId)"
      >
        <input
          v-if="editingId === s.sessionId"
          ref="inputRef"
          v-model="draft"
          class="title-input"
          maxlength="128"
          @click.stop
          @keydown.enter.prevent="commitRename"
          @keydown.esc.prevent="cancelRename"
          @blur="commitRename"
        />
        <div v-else class="title" title="双击重命名" @dblclick.stop="startRename(s)">
          {{ s.title || '新会话' }}
        </div>
        <div class="sub">
          <span>{{ relativeTime(s.updatedAt) }}</span>
          <span v-if="s.messageCount">{{ s.messageCount }} 条</span>
        </div>
        <button class="ghost del" title="删除会话" aria-label="删除会话" @click.stop="emit('remove', s.sessionId)">✕</button>
      </li>
    </ul>
  </aside>
</template>

<style scoped>
.side { height: 100%; display: flex; flex-direction: column; padding: var(--s-3); }

.brand { display: flex; align-items: center; gap: var(--s-3); padding: var(--s-1) var(--s-1) var(--s-3); }
.brand-mark {
  width: 32px;
  height: 32px;
  flex: 0 0 32px;
  display: grid;
  place-items: center;
  border: 1px solid color-mix(in srgb, var(--moss) 38%, var(--rule));
  border-radius: var(--r-1);
  color: var(--moss);
  font-family: var(--font-display);
  font-size: var(--fs-16);
}
.brand-text { display: flex; flex-direction: column; min-width: 0; }
.brand-name { font-family: var(--font-display); font-size: var(--fs-15); font-weight: 600; letter-spacing: 0.02em; }
.brand-sub { font-size: var(--fs-12); color: var(--ink-2); }

.new-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: var(--s-2);
  width: 100%;
  margin-bottom: var(--s-3);
}
.new-btn svg { width: 16px; height: 16px; }

.side-tip { padding: var(--s-2) var(--s-1); font-size: var(--fs-12); color: var(--ink-2); }

.list {
  list-style: none;
  margin: 0;
  padding: 0;
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.list li {
  position: relative;
  padding: var(--s-2) var(--s-8) var(--s-2) var(--s-3);
  border-radius: var(--r-1);
  cursor: pointer;
}
.list li::before {
  content: '';
  position: absolute;
  left: 0;
  top: 10px;
  bottom: 10px;
  width: 2px;
  border-radius: 1px;
  background: transparent;
}
.list li:hover { background: color-mix(in srgb, var(--ink) 4%, transparent); }
.list li.active::before { background: var(--moss); }
.list li.active .title { font-weight: 600; color: var(--ink); }

.title { font-size: var(--fs-13); color: var(--ink); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.title-input { width: 100%; font-size: var(--fs-13); }
.sub { display: flex; gap: var(--s-2); margin-top: 2px; font-size: var(--fs-12); color: var(--ink-2); }

.del {
  position: absolute;
  right: 2px;
  top: 50%;
  transform: translateY(-50%);
  width: 28px;
  min-width: 28px;
  height: 28px;
  min-height: 28px;
  padding: 0;
  opacity: 0;
}
.list li:hover .del,
.list li:focus-within .del { opacity: 1; }

@media (hover: none) {
  .del { opacity: 1; }
}
@media (max-width: 767px) {
  .list li { padding-top: var(--s-3); padding-bottom: var(--s-3); padding-right: var(--s-12); }
  .del { width: 44px; min-width: 44px; height: 44px; min-height: 44px; }
}
</style>
