<script setup lang="ts">
import { computed, ref } from 'vue'
import { ApiError } from '@/api/client'
import { confirmPolicy, isSchoolPage, previewPolicy, webSource, type PolicyPreview } from '@/api/webPolicy'
import { formatTime } from '@/utils/format'
import { policyBlocks } from '@/utils/policyPreview'

const emit = defineEmits<{ complete: [message: string]; refresh: [] }>()
const address = ref('')
const preview = ref<PolicyPreview>()
const blocks = computed(() => policyBlocks(preview.value?.body ?? ''))
const title = ref('')
const publisher = ref('')
const replace = ref(false)
const allowDuplicate = ref(false)
const error = ref('')
const loading = ref(false)
const saving = ref(false)
const busy = computed(() => loading.value || saving.value)
const canSubmit = computed(() => {
  const p = preview.value
  return !busy.value && p && !p.unchanged && title.value.trim() &&
    (!p.replacing || replace.value) && (!p.duplicateTitle || allowDuplicate.value)
})

function resetPreview() {
  preview.value = undefined
  replace.value = false
  allowDuplicate.value = false
  error.value = ''
}

async function parse(docId?: string) {
  if (busy.value) return
  resetPreview()
  loading.value = true
  try {
    if (docId) {
      address.value = ''
      address.value = await webSource(docId)
    }
    const url = address.value.trim()
    if (!isSchoolPage(url)) {
      error.value = '请填写一个以 https:// 开头的华电官网链接'
      return
    }
    const data = await previewPolicy(url)
    preview.value = data
    title.value = data.title
    publisher.value = data.publisher
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : '未能读取官网页面，请检查链接后重试'
  } finally {
    loading.value = false
  }
}

async function confirm() {
  if (!canSubmit.value || !preview.value) return
  saving.value = true
  error.value = ''
  try {
    const result = await confirmPolicy({
      token: preview.value.token, title: title.value.trim(), publisher: publisher.value.trim(),
      replace: replace.value, allowDuplicate: allowDuplicate.value
    })
    resetPreview()
    address.value = ''
    emit('complete', result.message || `入库成功，共 ${result.chunkCount} 个分块`)
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : '未确认入库结果，请刷新文档列表核对'
    emit('refresh')
  } finally {
    saving.value = false
  }
}

defineExpose({ busy, checkForUpdates: parse })
</script>

<template>
  <div class="web-policy" :aria-busy="busy">
    <form class="url-row" @submit.prevent="parse()">
      <input v-model="address" aria-label="官网链接地址" aria-describedby="policy-help"
             inputmode="url" placeholder="粘贴学校官网政策详情页链接" :spellcheck="false"
             :disabled="busy" @input="resetPreview" />
      <button :class="{ primary: !preview }" :disabled="busy || !address.trim()">
        {{ loading ? '正在解析…' : preview ? '重新解析' : '解析并预览' }}
      </button>
    </form>
    <p id="policy-help" class="muted">每次导入一个公开的静态网页。仅收录网页正文，附件请通过本地文件上传。</p>
    <section v-if="preview" class="preview" aria-label="政策预览">
      <div class="preview-head">
        <h2>核对政策内容</h2>
        <span class="tag brand">v{{ preview.revision }}</span>
        <a :href="preview.url" target="_blank" rel="noopener noreferrer">查看官网原文 ↗</a>
      </div>
      <div class="meta">
        <label class="field">
          <span>政策标题</span>
          <input v-model="title" :disabled="busy || preview.unchanged" maxlength="200" required />
        </label>
        <label class="field">
          <span>发布单位</span>
          <input v-model="publisher" :disabled="busy || preview.unchanged" maxlength="128" placeholder="未注明，可补充" />
        </label>
      </div>
      <div class="info muted">
        <span>发布于 {{ preview.publishedAt || '未知日期' }}</span>
        <span>抓取于 {{ formatTime(preview.fetchedAt) }}</span>
        <span>{{ preview.parser === 'NCEPU' ? '学校模板' : '通用解析，请核对正文是否完整' }}</span>
      </div>
      <div class="body" role="region" tabindex="0" aria-label="解析后的正文">
        <template v-for="(block, index) in blocks" :key="index">
          <h3 v-if="block.kind === 'heading'">{{ block.text }}</h3>
          <div v-else-if="block.kind === 'table'" class="table-scroll" tabindex="0">
            <table>
              <thead>
                <tr><th v-for="(label, i) in block.header" :key="i" scope="col">{{ label }}</th></tr>
              </thead>
              <tbody>
                <tr v-for="(row, r) in block.rows" :key="r">
                  <td v-for="(value, c) in row" :key="c">{{ value }}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <p v-else>{{ block.text }}</p>
        </template>
      </div>
      <p v-if="preview.unchanged" role="status" class="unchanged">该页面正文与当前版本相同，无需重复入库。</p>
      <template v-else>
        <div v-if="preview.replacing || preview.duplicateTitle" class="review">
          <label v-if="preview.replacing" class="check">
            <input v-model="replace" :disabled="busy" type="checkbox" />
            <span>官网正文有变动。确认更新后，新问答将使用 v{{ preview.revision }}，旧版仍可查阅。</span>
          </label>
          <label v-if="preview.duplicateTitle" class="check">
            <input v-model="allowDuplicate" :disabled="busy" type="checkbox" />
            <span>另一链接的《{{ preview.duplicateTitle }}》已有相同正文。确认仍要导入此页。</span>
          </label>
        </div>
        <div class="actions">
          <span class="muted">请核对适用年份及与现行手册的差异。预览保留 10 分钟。</span>
          <button class="ghost" :disabled="busy" @click="resetPreview">取消</button>
          <button class="primary" :disabled="!canSubmit" @click="confirm">
            {{ saving ? '正在入库…' : preview.replacing ? '确认更新' : '确认入库' }}
          </button>
        </div>
      </template>
    </section>
    <p v-if="error" role="alert">{{ error }}</p>
  </div>
</template>

<style scoped>
.web-policy { font-size: var(--fs-13); overflow-wrap: anywhere; }
.web-policy p { margin: 8px 0 0; }
.url-row, .preview-head, .info, .actions { display: flex; align-items: center; gap: 10px; }
.url-row input { flex: 1; min-width: 0; }
.web-policy input { min-width: 0; }
.muted { font-size: var(--fs-12); }
.preview { margin-top: 16px; padding-top: 16px; border-top: 1px solid var(--rule); }
.preview-head h2 { margin: 0; font: 600 var(--fs-16)/1.5 var(--font-display); }
.preview-head a { margin-left: auto; }
.preview-head a:hover { text-decoration: underline; text-underline-offset: 3px; }
.meta { display: grid; grid-template-columns: 2fr 1fr; gap: 12px; margin: 12px 0; }
.info, .actions, .preview-head { flex-wrap: wrap; gap: 6px 12px; }
.body {
  margin-top: 8px; padding: 14px 18px; border: 1px solid var(--rule); border-radius: var(--r-2);
  background: #f5f8f3; max-height: min(38vh, 340px); overflow: auto;
  line-height: 1.85; font-size: 14px;
}
.body h3 { color: var(--moss); font: 600 var(--fs-16)/1.65 var(--font-display); margin: 20px 0 0; }
.body p { white-space: pre-wrap; margin-top: 10px; }
.body .table-scroll { margin-top: 12px; border: 1px solid var(--rule); border-radius: var(--r-2); }
.body > :first-child { margin-top: 0; }
.body th, .body td { min-width: 6em; padding: 6px 10px; }
.body th { background: #e4eee4; color: var(--moss); white-space: normal; font-weight: 600; }
.body td { background: var(--surface); }
.review { display: grid; gap: 5px; margin-top: 12px; padding: 10px; border-radius: var(--r-2); background: var(--warn-soft); }
.review .check { cursor: pointer; color: var(--warn); gap: 8px; }
.check input { flex: none; }
.actions { margin-top: 12px; }
.actions span { margin-right: auto; }
.unchanged { color: var(--ok); }
[role="alert"] { color: var(--danger); }
@media (max-width: 560px) {
  .meta { grid-template-columns: 1fr; }
  .url-row { display: grid; grid-template-columns: minmax(0, 1fr); }
  .actions span { width: 100%; }
  .actions button { flex: 1; }
  .body { padding: 10px 12px; }
}
</style>
