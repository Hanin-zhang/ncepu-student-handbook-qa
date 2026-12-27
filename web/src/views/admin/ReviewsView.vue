<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { ApiError } from '@/api/client'
import { decideReview, reviewDetail, reviewPage, type ReviewDetail, type ReviewItem,
  type ReviewQueue, type ReviewStatus } from '@/api/reviews'
import { usePaged } from '@/utils/usePaged'
import { formatTime } from '@/utils/format'
import { renderMarkdown } from '@/utils/markdown'
import PaginationBar from '@/components/PaginationBar.vue'
import ErrorBanner from '@/components/ErrorBanner.vue'
import EmptyState from '@/components/EmptyState.vue'
import CitationList from '@/components/chat/CitationList.vue'

const labels = { WAITING: '待审核', APPROVED: '已通过', REJECTED: '已驳回' } as const
const { items, page, size, total, loading, error, run, setSize } = usePaged<ReviewItem>()
const queue = ref<ReviewQueue>()
const status = ref<ReviewStatus>('WAITING')
const selected = ref('')
const detail = ref<ReviewDetail>()
const detailError = ref('')
const notice = ref('')
const note = ref('')
const saving = ref(false)
let revision = 0
let timer: number

const duration = computed(() => {
  const seconds = queue.value?.stats.averageSeconds
  if (seconds == null) return '—'
  if (seconds < 60) return seconds + ' 秒'
  return seconds < 3600 ? Math.round(seconds / 60) + ' 分钟' : (seconds / 3600).toFixed(1) + ' 小时'
})

async function select(id: string) {
  if (saving.value || (id && id === selected.value && detail.value)) return
  selected.value = id
  detail.value = undefined
  detailError.value = note.value = ''
  if (!id) return
  try {
    const result = await reviewDetail(id)
    if (selected.value === id) detail.value = result
  } catch (e) {
    if (selected.value === id) detailError.value = e instanceof ApiError ? e.message : '无法读取审核详情'
  }
}

async function load(p = page.value, background = false): Promise<void> {
  if (saving.value) return
  const current = ++revision
  page.value = p
  await run(async () => {
    const result = await reviewPage(status.value, p, size.value)
    if (current === revision) queue.value = result
    return result.tasks
  })
  if (current !== revision || error.value || saving.value) return
  if (!items.value.length && p > 1) return load(Math.max(1, Math.ceil(total.value / size.value)), background)
  if (selected.value && items.value.some(row => row.messageId === selected.value)) return
  // 后台刷新发现任务已被他人处理时，不能把审核意见或下一次点击移到另一条回答。
  if (selected.value && background) {
    void select('')
    notice.value = '当前任务已移出列表，请重新选择。'
    return
  }
  void select(items.value[0]?.messageId || '')
}

function changeFilter(value: ReviewStatus) {
  if (saving.value) return
  status.value = value
  notice.value = ''
  items.value = []
  void select('')
  void load(1)
}

async function decide(approve: boolean) {
  const item = detail.value?.item
  if (!item || saving.value || (!approve && !note.value.trim())) return
  saving.value = true
  let refresh = false
  try {
    await decideReview(item, approve, note.value.trim())
    notice.value = approve ? '已通过，回答已发送给学生。' : '已驳回，学生将收到未通过提示。'
    refresh = true
  } catch (e) {
    notice.value = e instanceof ApiError ? e.message : '提交失败，请刷新确认任务状态。'
    refresh = e instanceof ApiError && (e.status === 409 || e.status === 404)
  } finally {
    saving.value = false
  }
  if (refresh) {
    void select('')
    await load()
  }
}

onMounted(() => {
  void load()
  timer = window.setInterval(() => {
    if (!document.hidden && !loading.value && !saving.value) void load(page.value, true)
  }, 15000)
})
onUnmounted(() => {
  revision++
  window.clearInterval(timer)
})
</script>

<template>
  <div class="page reviews">
    <header class="page-head">
      <div class="heading">
        <h1 class="page-title">回答审核</h1>
        <span v-if="queue" class="tag" :class="queue.mode ? 'ok' : ''">
          {{ queue.mode ? '人工审核中' : '新回答直接发送' }}
        </span>
      </div>
      <button class="ghost refresh" :disabled="loading || saving" @click="load()">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" aria-hidden="true">
          <path d="M20 10a8 8 0 1 0-1 6M20 4v6h-6" />
        </svg>刷新
      </button>
    </header>
    <p v-if="queue?.configWarning" class="warning" role="alert">审核配置读取失败，仍在使用上一次有效设置。</p>
    <dl class="card stats">
      <div><dt>待审核</dt><dd>{{ queue?.stats.waiting ?? '—' }}</dd></div>
      <div><dt>今日通过</dt><dd>{{ queue?.stats.approved ?? '—' }}</dd></div>
      <div><dt>今日驳回</dt><dd>{{ queue?.stats.rejected ?? '—' }}</dd></div>
      <div><dt>今日平均耗时</dt><dd>{{ duration }}</dd></div>
    </dl>
    <div class="tools">
      <div class="tabs" aria-label="审核状态">
        <button v-for="(label, key) in labels" :key="key" class="ghost" :aria-pressed="status === key"
                :disabled="saving" @click="changeFilter(key)">{{ label }}</button>
      </div>
      <span v-if="notice" role="status" class="notice">{{ notice }}</span>
    </div>
    <ErrorBanner :message="error" @retry="load()" />
    <div v-if="items.length || selected" class="desk">
      <aside class="card queue">
        <div class="queue-head">
          <b>{{ labels[status] }} · {{ total }}</b>
          <small>{{ status === 'WAITING' ? '最早提交优先' : '最近处理优先' }}</small>
        </div>
        <div class="rows">
          <button v-for="row in items" :key="row.messageId" class="ghost row"
                  :aria-pressed="selected === row.messageId" :disabled="saving" @click="select(row.messageId)">
            <span>{{ row.question }}</span>
            <small>{{ formatTime(row.reviewedAt || row.createdAt) }}</small>
          </button>
        </div>
        <PaginationBar v-if="total > 10" :total="total" :page="page" :size="size" @change="load"
                       @size-change="n => { if (!saving) { setSize(n); load(1) } }" />
      </aside>
      <section class="card reader" aria-label="审核详情">
        <ErrorBanner v-if="detailError" :message="detailError" @retry="select(selected)" />
        <template v-else-if="detail">
          <div class="meta">
            <span>学生提问</span><small>{{ formatTime(detail.item.createdAt) }}</small>
          </div>
          <h2>{{ detail.item.question }}</h2>
          <div class="meta">
            <span>{{ detail.item.status === 'APPROVED' ? '已发布回答' : '回答草稿' }}</span>
            <small>{{ detail.item.modelId }}</small>
          </div>
          <div class="answer" v-html="renderMarkdown(detail.answer)" />
          <CitationList :key="selected" :citations="detail.citations" :review="selected" />
          <footer v-if="detail.item.status === 'WAITING'">
            <label for="review-note">审核意见 <small>仅审核人员可见，驳回时必填</small></label>
            <textarea id="review-note" v-model="note" rows="2" maxlength="512" :disabled="saving"
                      placeholder="可记录依据、错误条款或驳回原因" />
            <div class="actions">
              <small>{{ note.length }} / 512</small>
              <button class="reject" :disabled="saving || !note.trim()" @click="decide(false)">驳回</button>
              <button class="primary" :disabled="saving" @click="decide(true)">通过并发送</button>
            </div>
          </footer>
          <footer v-else>
            <div class="meta"><span>{{ labels[detail.item.status] }} · {{ detail.item.reviewer }}</span>
              <small>{{ formatTime(detail.item.reviewedAt) }}</small></div>
            <p>{{ detail.item.reason || '未填写审核意见' }}</p>
          </footer>
        </template>
        <p v-else class="muted">{{ selected ? '正在读取草稿…' : '请选择一条回答' }}</p>
      </section>
    </div>
    <EmptyState v-else-if="!loading && !error" :text="'暂无' + labels[status] + '的回答'"
                :hint="status === 'WAITING' ? '新任务会自动出现在这里' : '可以切换状态查看其他记录'" />
  </div>
</template>

<style scoped>
.heading, .tools, .tabs, .actions, .queue-head, .meta, .reviews .refresh {
  display: flex; align-items: center; flex-wrap: wrap; gap: 10px;
}
.reviews .page-head { flex-direction: row; align-items: center; }
.refresh svg { width: 17px; height: 17px; }
.reviews small, .stats dt { color: var(--ink-2); font-size: var(--fs-12); font-weight: 400; }
.reviews .stats { display: grid; grid-template-columns: repeat(4, 1fr); margin: 0; padding: 18px 0; }
.stats div { border-left: 1px solid var(--rule); padding-inline: clamp(12px, 2vw, 32px); }
.stats div:first-child { border: none; color: var(--moss); }
.stats dd { font: 600 23px/1.3 var(--font-display); margin: 6px 0 0; font-variant-numeric: tabular-nums; }
.tools, .queue-head, .meta { justify-content: space-between; }
.tools { margin: 20px 0 14px; }
.tabs { gap: 4px; }
.tabs button[aria-pressed=true], .rows .row[aria-pressed=true] {
  color: var(--moss); background: color-mix(in srgb, var(--moss) 8%, var(--surface)); font-weight: 600;
}
.notice, .meta { font-size: 13px; color: var(--moss); }
.desk { display: grid; grid-template-columns: minmax(300px, 32%) minmax(0, 1fr); align-items: start; gap: 18px; }
.desk .queue { padding: 0; overflow: hidden; }
.queue-head, .queue :deep(.pager) { padding: 14px 16px; font-size: 14px; }
.queue :deep(.pager-right) { flex-wrap: wrap; gap: 6px; }
.rows { max-height: 56vh; overflow: auto; border-block: 1px solid var(--rule); }
.rows .row {
  width: 100%; height: auto; display: grid; gap: 6px; padding: 15px 16px; text-align: left;
  border-radius: 0; border-left: 3px solid transparent; white-space: normal; justify-content: stretch;
}
.rows .row + .row { border-top: 1px solid var(--rule); }
.rows .row[aria-pressed=true] { border-left-color: var(--moss); }
.row span { display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; line-height: 1.6; }
.desk .reader { padding: clamp(16px, 2vw, 28px); min-width: 0; }
.reader, .row span { overflow-wrap: anywhere; }
.reader h2 { font: 600 18px/1.6 var(--font-display); margin: 8px 0 20px; border-bottom: 1px solid var(--rule); padding-bottom: 18px; }
.meta span, footer label { font-weight: 600; }
.answer, footer p { line-height: 1.85; font-size: 15px; }
.answer :deep(p) { margin: 10px 0; }
footer { margin-top: 22px; padding-top: 18px; border-top: 1px solid var(--rule); font-size: 14px; }
footer small { margin-left: 5px; }
footer textarea { width: 100%; resize: vertical; margin: 10px 0; line-height: 1.6; padding: 10px; }
.actions small { margin: 0 auto 0 0; }
.actions .reject, .warning { color: var(--danger); }
@media (max-width: 960px) {
  .desk { grid-template-columns: minmax(0, 1fr); }
  .rows { max-height: 190px; }
}
@media (max-width: 560px) {
  .reviews .stats { grid-template-columns: repeat(2, 1fr); row-gap: 12px; padding: 12px 0; }
  .stats div:nth-child(3) { border: none; }
  .stats dd { font-size: 19px; }
  .actions { gap: 6px; }
}
</style>
