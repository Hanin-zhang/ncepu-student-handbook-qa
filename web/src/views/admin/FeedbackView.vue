<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ApiError } from '@/api/client'
import { feedbackPage, feedbackDetail, handleFeedback, reasons,
  type FeedbackItem, type FeedbackDetail, type Rating, type Reason } from '@/api/feedback'
import { usePaged } from '@/utils/usePaged'
import { formatTime } from '@/utils/format'
import PaginationBar from '@/components/PaginationBar.vue'
import EmptyState from '@/components/EmptyState.vue'
import ErrorBanner from '@/components/ErrorBanner.vue'
import CitationList from '@/components/chat/CitationList.vue'

const { items, total, page, size, loading, error, run, setSize } = usePaged<FeedbackItem>()
const status = ref('')
const rating = ref<Rating | ''>('')
const reason = ref<Reason | ''>('')
const modal = ref<HTMLDialogElement>()
const detail = ref<FeedbackDetail>()
const detailError = ref('')
const note = ref('')
const saving = ref(false)
let revision = 0

function load(p = 1) {
  page.value = p
  if (rating.value === 'HELPFUL') reason.value = ''
  return run(() => feedbackPage({
    page: p, size: size.value, rating: rating.value || undefined, reason: reason.value || undefined,
    handled: status.value ? status.value === 'done' : undefined
  }))
}

async function open(id: string) {
  const request = ++revision
  detail.value = undefined
  detailError.value = ''
  note.value = ''
  modal.value?.showModal()
  try {
    const data = await feedbackDetail(id)
    if (revision === request) detail.value = data
  } catch (e) {
    if (revision === request) detailError.value = e instanceof ApiError ? e.message : '加载失败，请重新打开'
  }
}

async function resolve() {
  if (!detail.value || saving.value) return
  saving.value = true
  detailError.value = ''
  try {
    await handleFeedback(detail.value.item, note.value.trim())
    modal.value?.close()
    const lastPending = status.value === 'pending' && items.value.length === 1
    await load(lastPending ? Math.max(1, page.value - 1) : page.value)
  } catch (e) {
    detailError.value = e instanceof ApiError ? e.message : '未能确认处理结果，请重试'
  } finally {
    saving.value = false
  }
}

onMounted(() => load())
</script>

<template>
  <div class="page">
    <header class="page-head">
      <h1 class="page-title">反馈管理</h1>
      <span class="page-note" role="status">{{ loading ? '正在加载…' : `共 ${total} 条反馈` }}</span>
    </header>
    <div class="filters">
      <div class="filter-conds">
        <select v-model="status" aria-label="处理状态" @change="load()">
          <option value="">全部状态</option><option value="pending">待处理</option><option value="done">已处理</option>
        </select>
        <select v-model="rating" aria-label="评价" @change="load()">
          <option value="">全部评价</option><option value="HELPFUL">有帮助</option><option value="UNHELPFUL">没有帮助</option>
        </select>
        <select v-model="reason" aria-label="反馈原因" :disabled="rating === 'HELPFUL'" @change="load()">
          <option value="">全部原因</option>
          <option v-for="(label, key) in reasons" :key="key" :value="key">{{ label }}</option>
        </select>
      </div>
      <span class="filter-sep" aria-hidden="true" />
      <button @click="status = ''; rating = ''; reason = ''; load()">重置</button>
      <button class="primary" :disabled="loading" @click="load(page)">刷新</button>
    </div>
    <ErrorBanner :message="error" @retry="load(page)" />
    <section class="sheet">
      <EmptyState v-if="!items.length && !loading && !error" text="暂无反馈" hint="换个筛选条件，或稍后再来查看" />
      <div v-if="items.length" class="table-scroll">
        <table class="records">
          <thead><tr><th>更新时间</th><th>用户</th><th>原问题</th><th>评价与原因</th><th>补充说明</th><th>状态</th><th>操作</th></tr></thead>
          <tbody>
            <tr v-for="row in items" :key="row.messageId">
              <td data-label="更新时间" class="time">{{ formatTime(row.updatedAt) }}</td>
              <td data-label="用户"><div class="clip">{{ row.username || '—' }}</div></td>
              <td data-label="原问题"><div class="clip">{{ row.question || '—' }}</div></td>
              <td data-label="评价与原因">
                <span class="tag" :class="row.rating === 'HELPFUL' ? 'ok' : 'warn'">{{ row.rating === 'HELPFUL' ? '有帮助' : '没有帮助' }}</span>
                <small v-if="row.reason">{{ reasons[row.reason] }}</small>
              </td>
              <td data-label="补充说明"><div class="clip">{{ row.note || '—' }}</div></td>
              <td data-label="状态"><span :class="{pending: !row.handledAt}">{{ row.handledAt ? '已处理' : '待处理' }}</span></td>
              <td data-label="操作"><button :disabled="saving" @click="open(row.messageId)">{{ row.handledAt ? '查看' : '查看并处理' }}</button></td>
            </tr>
          </tbody>
        </table>
      </div>
      <div class="sheet-foot">
        <PaginationBar :total="total" :page="page" :size="size" @change="load" @size-change="n => { setSize(n); load() }" />
      </div>
    </section>
    <dialog ref="modal" aria-labelledby="feedback-title" @cancel="saving && $event.preventDefault()">
      <header>
        <h2 id="feedback-title">反馈详情</h2>
        <button class="ghost" :disabled="saving" aria-label="关闭详情" @click="modal?.close()">关闭</button>
      </header>
      <div class="body">
        <template v-if="detail">
          <section class="evaluation">
            <strong>{{ detail.item.rating === 'HELPFUL' ? '有帮助' : '没有帮助' }}</strong>
            <span v-if="detail.item.reason"> · {{ reasons[detail.item.reason] }}</span>
            <p v-if="detail.item.note">{{ detail.item.note }}</p>
            <small>{{ detail.item.username }} · {{ formatTime(detail.item.updatedAt) }}</small>
          </section>
          <h3>学生提问</h3>
          <p>{{ detail.item.question || '未找到原问题' }}</p>
          <h3>助手回答 <span class="model">{{ detail.modelId }}</span></h3>
          <p>{{ detail.answer }}</p>
          <CitationList :citations="detail.citations" />
          <section v-if="detail.item.handledAt" class="handled">
            <h3>已处理</h3>
            <p>{{ detail.item.handlingNote || '无处理备注' }}</p>
            <small>{{ detail.item.handler }} · {{ formatTime(detail.item.handledAt) }}</small>
          </section>
          <form v-else @submit.prevent="resolve">
            <label class="field">处理备注（仅管理员可见）
              <textarea v-model="note" rows="3" maxlength="500" :disabled="saving" placeholder="可记录已核对的条款或后续修正建议" />
            </label>
            <footer>
              <small>{{ note.length }}/500</small>
              <button type="submit" class="primary" :disabled="saving">{{ saving ? '保存中…' : '标记为已处理' }}</button>
            </footer>
          </form>
        </template>
        <div v-else-if="!detailError" role="status">正在加载问答…</div>
        <div v-if="detailError" role="alert">{{ detailError }}</div>
      </div>
    </dialog>
  </div>
</template>

<style scoped>
.time, td:last-child, td:nth-last-child(2) { white-space: nowrap; }
.clip { overflow-wrap: anywhere; display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 2; overflow: hidden; max-width: 24em; }
.pending { font-weight: 600; color: var(--moss); }
small { display: block; font-size: 12px; margin-top: 5px; color: var(--ink-2); }
dialog { width: min(620px, 94vw); max-height: 88dvh; background: var(--surface); color: var(--ink); border: 1px solid var(--rule); border-radius: 16px; padding: 0; overflow-wrap: anywhere; }
dialog::backdrop { background: rgba(24, 38, 29, .38); }
dialog header, footer { display: flex; align-items: center; justify-content: space-between; }
dialog header { position: sticky; top: 0; padding: 14px 22px; border-bottom: 1px solid var(--rule); background: var(--surface); z-index: 1; }
.body { padding: 20px 22px; }
h2 { font: 600 19px var(--font-display); margin: 0; }
h3 { font-size: 14px; margin: 18px 0 6px; color: var(--moss); }
.model { font-size: 12px; font-weight: 400; color: var(--ink-2); }
p { white-space: pre-wrap; line-height: 1.8; font-size: 14px; margin: 6px 0; }
.evaluation { background: var(--brand-soft); padding: 14px; border-radius: 10px; color: var(--moss); }
.handled, form { border-top: 1px solid var(--rule); margin-top: 18px; }
form { padding-top: 16px; }
footer { margin-top: 10px; }
textarea { resize: vertical; }
[role=alert] { color: var(--danger); margin-top: 10px; }
</style>
