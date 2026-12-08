<script setup lang="ts">
import { computed } from 'vue'
import CitationList from './CitationList.vue'
import { renderMarkdown } from '@/utils/markdown'
import type { Citation } from '@/api/types'

export interface UiMessage {
  id: string
  /** SSE 原文累积；界面显示 content，打字机从 raw 逐步搬到 content */
  raw?: string
  role: 'USER' | 'ASSISTANT'
  content: string
  status: 'PENDING' | 'OK' | 'REFUSED' | 'ERROR' | 'STREAMING' | 'ABORTED'
  refusalReason?: string | null
  errorCode?: string | null
  errorMessage?: string | null
  citations: Citation[]
  latencyMs?: number | null
  createdAt?: string
}

const props = defineProps<{ message: UiMessage; thinkingSeconds?: number; typing?: boolean }>()

const html = computed(() => renderMarkdown(props.message.content))
const isStreaming = computed(() => props.typing === true)

const REFUSAL_LABEL: Record<string, string> = {
  OUT_OF_DOMAIN: '超出学生手册范围',
  QUESTION_BANNED: '问题含违禁词',
  ANSWER_BANNED: '答案含违禁词'
}
</script>

<template>
  <div class="msg" :class="message.role === 'USER' ? 'mine' : 'theirs'">
    <div class="bubble">
      <template v-if="message.role === 'ASSISTANT' && message.status === 'REFUSED'">
        <div class="refusal">
          <div class="refusal-head">
            <span class="tag warn">{{ REFUSAL_LABEL[message.refusalReason || ''] || '无法回答' }}</span>
          </div>
          <div class="refusal-text">{{ message.content }}</div>
        </div>
      </template>
      <template v-else>
        <div v-if="message.content" class="text markdown">
          <span v-html="html" />
          <span v-if="isStreaming" class="cursor" />
        </div>
        <div v-else-if="message.status === 'STREAMING' || message.status === 'PENDING'" class="muted dots">
          <span class="dot" /><span class="dot" /><span class="dot" />
          <span>思考中{{ thinkingSeconds ? ` · ${thinkingSeconds}s` : '…' }}</span>
        </div>
        <div v-else-if="message.status === 'ABORTED'" class="muted">（已停止生成）</div>
      </template>

      <div v-if="message.status === 'ERROR'" class="msg-error">
        <span class="tag err">{{ message.errorCode || 'ERROR' }}</span>
        <span>{{ message.errorMessage || '生成失败' }}</span>
      </div>

      <CitationList v-if="message.role === 'ASSISTANT' && message.status === 'OK'" :citations="message.citations" />

      <div v-if="message.role === 'ASSISTANT' && message.latencyMs" class="muted meta">耗时 {{ message.latencyMs }} ms</div>
    </div>
  </div>
</template>

<style scoped>
.markdown :deep(p) { margin: 0 0 8px; }
.markdown :deep(p:last-child) { margin-bottom: 0; }
.markdown :deep(ul), .markdown :deep(ol) { margin: 4px 0 8px; padding-left: 22px; }
.markdown :deep(li) { margin: 2px 0; }
.markdown :deep(strong) { font-weight: 600; }
.markdown :deep(code) { background: var(--bg-soft); padding: 1px 5px; border-radius: 4px; font-size: 12px; }
.markdown :deep(h2), .markdown :deep(h3), .markdown :deep(h4) { margin: 10px 0 6px; font-size: 15px; }
.cursor {
  display: inline-block; width: 7px; height: 15px; margin-left: 2px; vertical-align: -2px;
  background: var(--brand); border-radius: 1px; animation: blink 1s steps(2, start) infinite;
}
.dots { display: flex; align-items: center; gap: 4px; font-size: 13px; }
.dots .dot { width: 5px; height: 5px; border-radius: 50%; background: var(--text-3); animation: bounce 1.2s infinite; }
.dots .dot:nth-child(2) { animation-delay: 0.15s; }
.dots .dot:nth-child(3) { animation-delay: 0.3s; }
@keyframes blink { 0%, 100% { opacity: 1; } 50% { opacity: 0; } }
@keyframes bounce { 0%, 100% { transform: translateY(0); opacity: 0.5; } 50% { transform: translateY(-3px); opacity: 1; } }
.msg { display: flex; margin-bottom: 16px; }
.msg.mine { justify-content: flex-end; }
.bubble { max-width: 760px; }
.msg.mine .bubble {
  background: var(--brand-soft); border: 1px solid #dbe5fd; border-radius: 12px 12px 2px 12px; padding: 10px 14px;
}
.msg.theirs .bubble { padding: 2px 0; }
.text { white-space: pre-wrap; word-break: break-word; }
.dots { font-size: 13px; }
.refusal { border: 1px solid #f2d9a8; background: var(--warn-soft); border-radius: var(--radius); padding: 10px 14px; }
.refusal-head { margin-bottom: 6px; }
.refusal-text { color: var(--text-2); }
.msg-error { margin-top: 8px; display: flex; align-items: center; gap: 8px; color: var(--danger); font-size: 13px; }
.meta { font-size: 12px; margin-top: 6px; }
</style>
