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
    <button class="primary new-btn" @click="emit('create')">＋ 新对话</button>

    <div v-if="loading" class="muted side-tip">加载中…</div>
    <div v-else-if="!sessions.length" class="muted side-tip">还没有会话，提问会自动创建。</div>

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
        <div class="sub muted">
          <span>{{ relativeTime(s.updatedAt) }}</span>
          <span v-if="s.messageCount">· {{ s.messageCount }} 条</span>
        </div>
        <button class="ghost del" title="删除会话" @click.stop="emit('remove', s.sessionId)">✕</button>
      </li>
    </ul>
  </aside>
</template>

<style scoped>
.side { width: 240px; background: var(--bg-sider); border-right: 1px solid var(--border); display: flex; flex-direction: column; padding: 12px; }
.new-btn { width: 100%; margin-bottom: 10px; }
.side-tip { font-size: 12px; padding: 8px 4px; }
.list { list-style: none; margin: 0; padding: 0; overflow-y: auto; flex: 1; display: flex; flex-direction: column; gap: 2px; }
.list li { position: relative; padding: 8px 28px 8px 10px; border-radius: var(--radius-sm); cursor: pointer; }
.list li:hover { background: rgba(0, 0, 0, 0.04); }
.list li.active { background: #fff; box-shadow: var(--shadow); }
.title { font-size: 13px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.title-input { width: 100%; font-size: 13px; padding: 2px 6px; border-radius: 4px; border: 1px solid var(--brand); }
.sub { font-size: 11px; display: flex; gap: 4px; }
.del { position: absolute; right: 4px; top: 6px; padding: 2px 6px; font-size: 12px; opacity: 0; }
.list li:hover .del { opacity: 1; }
</style>
