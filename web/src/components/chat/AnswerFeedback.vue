<script setup lang="ts">
import { nextTick, ref } from 'vue'
import { ApiError } from '@/api/client'
import { reasons, submitFeedback, type FeedbackState, type Reason, type Rating } from '@/api/feedback'

const props = defineProps<{ id: string; feedback?: FeedbackState | null }>()
const emit = defineEmits<{ saved: [value: FeedbackState] }>()
const editing = ref(false)
const saving = ref(false)
const error = ref('')
const reason = ref<Reason | null>(null)
const note = ref('')
const form = ref<HTMLFormElement>()

function edit() {
  error.value = ''
  editing.value = !editing.value
  if (editing.value) {
    reason.value = props.feedback?.reason ?? null
    note.value = props.feedback?.note ?? ''
    void nextTick(() => form.value?.scrollIntoView({ block: 'nearest' }))
  }
}

async function save(rating: Rating) {
  if (saving.value || props.feedback?.handled) return
  const negative = rating === 'UNHELPFUL'
  saving.value = true
  error.value = ''
  try {
    const result = await submitFeedback(props.id, {
      rating, reason: negative ? reason.value : null,
      note: negative ? note.value.trim() || null : null, version: props.feedback?.version ?? 0
    })
    emit('saved', result)
    editing.value = false
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : '未能确认提交，请重试'
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div class="evaluation" :aria-busy="saving">
    <div class="actions">
      <button type="button" class="vote" :aria-pressed="feedback?.rating === 'HELPFUL'"
        :disabled="saving || feedback?.handled || feedback?.rating === 'HELPFUL'" @click="save('HELPFUL')">
        <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M7 10H3v11h4zM7 10l5-8c2 0 3 1 3 3l-1 4h5a2 2 0 0 1 2 2l-2 8q-.4 2-2 2H7" /></svg>
        有帮助
      </button>
      <button type="button" class="vote" :aria-pressed="feedback?.rating === 'UNHELPFUL'"
        :aria-expanded="editing" :disabled="saving || feedback?.handled" @click="edit">
        <svg viewBox="0 0 24 24" aria-hidden="true"><path transform="rotate(180 12 12)" d="M7 10H3v11h4zM7 10l5-8c2 0 3 1 3 3l-1 4h5a2 2 0 0 1 2 2l-2 8q-.4 2-2 2H7" /></svg>
        没有帮助
      </button>
      <span role="status">{{ saving ? '提交中…' : feedback?.handled ? '已处理' : feedback ? '感谢反馈' : '' }}</span>
    </div>
    <div v-if="feedback?.handled && feedback.reason" class="summary">{{ reasons[feedback.reason] }}{{ feedback.note ? ' · ' + feedback.note : '' }}</div>
    <form v-if="editing" ref="form" @submit.prevent="save('UNHELPFUL')">
      <fieldset :disabled="saving">
        <legend>哪里需要改进？</legend>
        <div class="choices">
          <label v-for="(label, key) in reasons" :key="key">
            <input v-model="reason" type="radio" name="reason" :value="key" required />
            <span>{{ label }}</span>
          </label>
        </div>
        <textarea v-model="note" maxlength="500" rows="3" aria-label="补充说明"
          :placeholder="reason === 'OTHER' ? '请说明具体问题' : '补充说明（选填）'" />
        <footer>
          <span>{{ note.length }}/500</span>
          <button type="button" class="ghost" @click="edit">取消</button>
          <button type="submit" class="primary" :disabled="!reason || (reason === 'OTHER' && !note.trim())">提交反馈</button>
        </footer>
      </fieldset>
    </form>
    <div v-if="error" role="alert">{{ error }}</div>
  </div>
</template>

<style scoped>
.evaluation { font-size: 12px; margin-top: 8px; color: var(--ink-2); }
.actions, footer, .choices { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.actions .vote { display: inline-flex; gap: 5px; align-items: center; height: 32px; padding: 0 9px; border: 1px solid transparent; background: none; color: inherit; font-size: 13px; border-radius: 16px; }
.actions .vote:hover:not(:disabled), .actions .vote[aria-pressed=true] { background: #e8f2eb; color: var(--moss); opacity: 1; }
.actions .vote:disabled { cursor: default; }
.vote svg { width: 16px; height: 16px; fill: none; stroke: currentColor; stroke-width: 1.7; stroke-linejoin: round; }
form { margin-top: 8px; scroll-margin-bottom: 12px; padding: 14px; border: 1px solid var(--rule); border-radius: 14px; background: var(--surface); width: min(460px, 100%); }
fieldset { border: 0; min-width: 0; margin: 0; padding: 0; }
legend { font-size: 14px; font-weight: 600; color: var(--ink); }
.choices { margin: 12px 0; }
label { position: relative; cursor: pointer; }
label input[type=radio] { position: absolute; opacity: 0; width: 1px; height: 1px; min-height: 0; padding: 0; }
label span { display: block; border: 1px solid var(--rule); border-radius: 16px; padding: 6px 10px; }
label input:checked + span { color: var(--moss); background: #e8f2eb; border-color: var(--moss); }
label input:focus-visible + span { outline: 2px solid var(--moss); }
textarea { width: 100%; resize: vertical; font-size: 14px; }
footer { margin-top: 8px; }
footer span { margin-right: auto; }
[role=alert] { color: #a63428; }
.summary { overflow-wrap: anywhere; padding: 5px 9px; }
</style>
