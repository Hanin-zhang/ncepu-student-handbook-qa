<script setup lang="ts">
import CitationList from './CitationList.vue'
import type { Citation } from '@/api/types'

export interface UiMessage {
  id: string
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

defineProps<{ message: UiMessage }>()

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
        <div v-if="message.content" class="text">{{ message.content }}</div>
        <div v-else-if="message.status === 'STREAMING' || message.status === 'PENDING'" class="muted dots">思考中…</div>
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
