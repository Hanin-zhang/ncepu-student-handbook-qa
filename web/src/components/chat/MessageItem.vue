<script setup lang="ts">
import { computed } from 'vue'
import CitationList from './CitationList.vue'
import AnswerFeedback from './AnswerFeedback.vue'
import type { FeedbackState } from '@/api/feedback'
import { renderMarkdown } from '@/utils/markdown'
import type { Citation } from '@/api/types'

export interface UiMessage {
  id: string
  feedback?: FeedbackState | null
  /** SSE 原文累积；界面显示 content，打字机从 raw 逐步搬到 content */
  raw?: string
  role: 'USER' | 'ASSISTANT'
  content: string
  status: 'PENDING' | 'REVIEWING' | 'OK' | 'REFUSED' | 'ERROR' | 'STREAMING' | 'ABORTED'
  refusalReason?: string | null
  errorCode?: string | null
  errorMessage?: string | null
  citations: Citation[]
  latencyMs?: number | null
  createdAt?: string
}

const props = defineProps<{ message: UiMessage; thinkingSeconds?: number; typing?: boolean }>()
defineEmits<{ feedback: [value: FeedbackState] }>()

const html = computed(() => renderMarkdown(props.message.content))
const isStreaming = computed(() => props.typing === true)

const REFUSAL_LABEL: Record<string, string> = {
  REVIEW_REJECTED: '审核未通过',
  OUT_OF_DOMAIN: '超出学生手册范围',
  QUESTION_BANNED: '问题含违禁词',
  ANSWER_BANNED: '答案含违禁词'
}
</script>

<template>
  <div class="msg" :class="message.role === 'USER' ? 'mine' : 'theirs'">
    <img
      v-if="message.role === 'ASSISTANT'"
      class="avatar assistant"
      src="/handbook.svg"
      alt=""
      aria-hidden="true"
    />

    <div class="bubble">
      <div v-if="message.role === 'ASSISTANT'" class="byline">华电手册助手</div>
      <div v-if="message.status === 'REVIEWING'" class="waiting" role="status">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" aria-hidden="true">
          <circle cx="12" cy="12" r="9" /><path d="M12 7v5l3 2" />
        </svg>
        <div><strong>等待人工审核</strong><br>审核完成后会自动更新，也可以稍后回到本对话查看。</div>
      </div>
      <template v-else-if="message.role === 'ASSISTANT' && message.status === 'REFUSED'">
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
          <span>思考中{{ thinkingSeconds ? ` ${thinkingSeconds}s` : '…' }}</span>
        </div>
        <div v-else-if="message.status === 'ABORTED'" class="muted">（已停止生成）</div>
      </template>

      <div v-if="message.status === 'ERROR'" class="msg-error">
        <span class="tag err">{{ message.errorCode || 'ERROR' }}</span>
        <span>{{ message.errorMessage || '生成失败' }}</span>
      </div>

      <CitationList v-if="message.role === 'ASSISTANT' && message.status === 'OK'" :citations="message.citations" />

      <div v-if="message.role === 'ASSISTANT' && message.latencyMs" class="muted meta">耗时 {{ message.latencyMs }} ms</div>
      <AnswerFeedback
        v-if="message.role === 'ASSISTANT' && message.status === 'OK' && !isStreaming && message.content.trim()"
        :id="message.id" :feedback="message.feedback" @saved="$emit('feedback', $event)"
      />
    </div>

    <div v-if="message.role === 'USER'" class="avatar me" aria-hidden="true">我</div>
  </div>
</template>

<style scoped>
.msg { display: flex; gap: var(--s-3); margin-bottom: var(--s-6); align-items: flex-start; }
.msg.mine { justify-content: flex-end; align-items: flex-end; }
.byline { font-weight: 600; color: var(--moss); margin-bottom: 9px; }

.avatar {
  flex: 0 0 26px;
  width: 26px;
  height: 26px;
  display: grid;
  place-items: center;
  border: 1px solid var(--rule);
  border-radius: var(--r-1);
  font-family: var(--font-display);
  font-size: var(--fs-13);
  line-height: 1;
}
.avatar.assistant {
  flex-basis: 32px;
  width: 32px;
  height: 32px;
  object-fit: contain;
  background: #e8f1e7;
  padding: 4px;
  border-color: transparent;
}
.avatar.me { color: #fff; background: var(--moss); border: 0; border-radius: 50%; }

.bubble { min-width: 0; max-width: min(720px, 100%); }
.msg.theirs .bubble { max-width: 100%; flex: 1; padding-top: 2px; }
.msg.mine .bubble {
  max-width: min(560px, 100%);
  padding: 11px 18px;
  background: #e5f0e6;
  border-radius: 18px 18px 5px 18px;
}

.text {
  font-size: var(--fs-16);
  line-height: 1.85;
  color: var(--ink);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.markdown :deep(p) { margin: 0 0 12px; }
.markdown :deep(p:last-child) { margin-bottom: 0; }
.markdown :deep(ul),
.markdown :deep(ol) { margin: 4px 0 12px; padding-left: 22px; }
.markdown :deep(li) { margin: 2px 0; }
.markdown :deep(strong) { font-weight: 600; }
.markdown :deep(code) {
  padding: 1px 5px;
  border: 1px solid var(--rule);
  border-radius: var(--r-1);
  background: var(--surface);
  font-size: var(--fs-12);
}
.markdown :deep(h2),
.markdown :deep(h3),
.markdown :deep(h4) {
  margin: 16px 0 8px;
  font-family: var(--font-display);
  font-size: var(--fs-18);
  font-weight: 600;
}

.cursor {
  display: inline-block;
  width: 7px;
  height: 15px;
  margin-left: 2px;
  vertical-align: -2px;
  background: var(--moss);
  border-radius: 1px;
  animation: blink 1s steps(2, start) infinite;
}

.dots { display: flex; align-items: center; gap: var(--s-1); font-size: var(--fs-13); }
.dots .dot { width: 5px; height: 5px; border-radius: 50%; background: var(--ink-2); animation: bounce 1.2s infinite; }
.dots .dot:nth-child(2) { animation-delay: 0.15s; }
.dots .dot:nth-child(3) { animation-delay: 0.3s; }

@keyframes blink { 0%, 100% { opacity: 1; } 50% { opacity: 0; } }
@keyframes bounce { 0%, 100% { transform: translateY(0); opacity: 0.5; } 50% { transform: translateY(-3px); opacity: 1; } }

.waiting { display: flex; gap: 10px; color: var(--ink-2); font-size: 14px; line-height: 1.8; }
.waiting strong, .waiting svg { color: var(--moss); }
.waiting svg { flex: none; width: 20px; height: 20px; margin-top: 3px; }
.refusal {
  padding: var(--s-3) var(--s-4);
  border: 1px solid color-mix(in srgb, var(--warn) 24%, var(--rule));
  border-left-width: 3px;
  border-radius: var(--r-1);
  background: var(--warn-soft);
}
.refusal-head { margin-bottom: var(--s-1); }
.refusal-text { color: var(--ink-2); line-height: 1.8; }

.msg-error {
  margin-top: var(--s-2);
  display: flex;
  align-items: flex-start;
  gap: var(--s-2);
  color: var(--danger);
  font-size: var(--fs-13);
}
.meta { margin-top: var(--s-2); font-size: var(--fs-12); }

@media (max-width: 767px) {
  .msg { gap: var(--s-2); margin-bottom: var(--s-4); }
  .bubble,
  .msg.mine .bubble { max-width: 100%; }
  .text { font-size: var(--fs-16); }
}

@media (prefers-reduced-motion: reduce) {
  .cursor,
  .dots .dot { animation: none; }
}
</style>
