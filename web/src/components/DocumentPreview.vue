<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue'
import DOMPurify from 'dompurify'
import { authHeaders } from '@/api/client'
import type { DocumentItem } from '@/api/types'
import type { PDFDocumentLoadingTask, PDFDocumentProxy, RenderTask } from 'pdfjs-dist'

interface Section { page: number; path: string; clause: string; text: string; table: boolean }
interface Preview { pages: number; html: string; sections: Section[]; warnings: string[] }
const props = defineProps<{ doc: DocumentItem }>()
const emit = defineEmits<{ close: [] }>()
const url = '/api/admin/documents/' + encodeURIComponent(props.doc.docId) + '/preview'
const dialog = ref<HTMLDialogElement>()
const canvas = ref<HTMLCanvasElement>()
const parsed = ref<HTMLElement>()
const source = ref<HTMLElement>()
const data = ref<Preview>()
const page = ref(1)
const query = ref('')
const zoom = ref(1)
const error = ref('')
const pageError = ref('')
const rendering = ref(false)
const controller = new AbortController()
let loadTask: PDFDocumentLoadingTask | undefined
let pdf: PDFDocumentProxy | undefined
let renderingTask: RenderTask | undefined
let revision = 0
const matches = computed(() => {
  const term = query.value.trim().toLowerCase()
  return data.value?.sections.filter(s => term
    ? (s.path + s.clause + s.text).toLowerCase().includes(term)
    : !s.page || s.page === page.value) || []
})

function rows(text: string) {
  return text.split('\n').filter((_, i) => i !== 1)
    .map(line => line.slice(1, -1).split(/(?<!\\)\|/).map(cell => cell.trim().replaceAll('\\|', '|')))
}

async function read(original = false) {
  const res = await fetch(url + (original ? '?original=true' : ''), {
    headers: authHeaders(), signal: controller.signal, cache: 'no-store'
  })
  if (!res.ok) throw new Error('预览不可用，请确认登录状态及文档是否仍存在。')
  return res
}

async function showPage(num: number) {
  page.value = Math.max(1, Math.min(pdf?.numPages || data.value?.pages || 1, Math.round(num) || 1))
  if (!query.value) parsed.value?.scrollTo(0, 0)
  if (!pdf || !canvas.value) return
  const current = ++revision
  pageError.value = ''
  rendering.value = true
  renderingTask?.cancel()
  source.value?.scrollTo(0, 0)
  try {
    const item = await pdf.getPage(page.value)
    if (current !== revision) return
    const view = item.getViewport({ scale: 1 })
    const viewport = item.getViewport({ scale: 1600 / Math.max(view.width, view.height) })
    const el = canvas.value
    el.width = viewport.width
    el.height = viewport.height
    renderingTask = item.render({ canvas: el, viewport })
    await renderingTask.promise
  } catch {
    if (current === revision) pageError.value = '本页绘制失败，仍可查看解析结果。'
  } finally {
    if (current === revision) rendering.value = false
  }
}

onMounted(async () => {
  dialog.value?.showModal()
  try {
    const preview: Preview = await (await read()).json()
    preview.html = DOMPurify.sanitize(preview.html, {
      ALLOWED_TAGS: ['h1','h2','h3','h4','h5','h6','p','br','strong','em','u','sup','sub','ol','ul','li','table','tbody','thead','th','tr','td','b','i'],
      ALLOWED_ATTR: ['rowspan','colspan'], ALLOW_DATA_ATTR: false
    })
    data.value = preview
    if (!preview.pages) return
    rendering.value = true
    const [lib, worker, file] = await Promise.all([
      import('pdfjs-dist'), import('pdfjs-dist/build/pdf.worker.min.mjs?url'), read(true)
    ])
    const bytes = await file.arrayBuffer()
    if (controller.signal.aborted) return
    lib.GlobalWorkerOptions.workerSrc = worker.default
    const options = { data: bytes, isEvalSupported: false }
    loadTask = lib.getDocument(options)
    pdf = await loadTask.promise
    await nextTick()
    await showPage(1)
  } catch (e) {
    if (controller.signal.aborted) return
    if (data.value) pageError.value = 'PDF 原文暂时无法显示，仍可翻页查看解析结果。'
    else error.value = e instanceof Error && e.message.startsWith('预览不可用') ? e.message : '无法载入预览，请稍后重试。'
  } finally {
    rendering.value = false
  }
})
onUnmounted(() => {
  revision++
  controller.abort()
  renderingTask?.cancel()
  void loadTask?.destroy()
})
</script>

<template>
  <dialog ref="dialog" class="compare" aria-labelledby="compare-title" @cancel.prevent="emit('close')">
    <header>
      <span class="format">{{ doc.fileName.split('.').pop()?.toUpperCase() }}</span>
      <h2 id="compare-title">{{ doc.fileName }}</h2>
      <button autofocus @click="emit('close')">关闭</button>
    </header>
    <p v-if="error" role="alert" class="hint">{{ error }}</p>
    <p v-else-if="!data" class="hint">正在载入文档…</p>
    <template v-else>
      <details v-if="data.warnings.length" class="warnings">
        <summary>{{ data.warnings[0] }}{{ data.warnings.length > 1 ? '（共 ' + data.warnings.length + ' 项）' : '' }}</summary>
        <p v-for="w in data.warnings.slice(1)" :key="w">{{ w }}</p>
      </details>
      <div class="panes">
        <section>
          <div class="tools">
            <strong>{{ data.pages ? '原文' : '原文 · Word 排版转换' }}</strong>
            <template v-if="data.pages">
              <button aria-label="上一页" :disabled="page <= 1 || rendering" @click="showPage(page-1)">‹</button>
              <input class="number" type="number" aria-label="页码" min="1" :max="data.pages" :value="page"
                @change="showPage(Number(($event.target as HTMLInputElement).value))" />
              <span>/ {{ data.pages }}</span>
              <button aria-label="下一页" :disabled="page >= data.pages || rendering" @click="showPage(page+1)">›</button>
              <button :disabled="!!pageError" @click="zoom = zoom === 1 ? 1.6 : 1">{{ zoom === 1 ? '放大' : '适宽' }}</button>
            </template>
          </div>
          <div ref="source" class="paper">
            <template v-if="data.pages">
              <p v-if="rendering" role="status">正在绘制原文…</p>
              <p v-else-if="pageError" role="alert">{{ pageError }}</p>
              <canvas v-show="!rendering && !pageError" ref="canvas" :style="{ width: (100 * zoom) + '%' }" />
            </template>
            <article v-else class="word" v-html="data.html" />
          </div>
        </section>
        <section>
          <div class="tools">
            <strong>解析结果</strong>
            <span>{{ matches.length }} 段</span>
            <input v-model="query" type="search" aria-label="搜索全文" placeholder="搜索全文或条款" />
          </div>
          <div ref="parsed" class="blocks">
            <p v-if="!matches.length" class="hint">{{ query ? '没有找到匹配内容' : '本页没有可提取的正文' }}</p>
            <article v-for="(s, i) in matches" :key="i">
              <div class="path">
                <button v-if="query && s.page" @click="showPage(s.page)">定位第 {{ s.page }} 页</button>
                {{ s.path }} <b v-if="s.clause">{{ s.clause }}</b>
              </div>
              <div v-if="s.table" class="table-wrap">
                <table>
                  <tbody>
                    <tr v-for="(row, r) in rows(s.text)" :key="r">
                      <td v-for="(cell, col) in row" :key="col">{{ cell }}</td>
                    </tr>
                  </tbody>
                </table>
              </div>
              <div v-else class="text">{{ s.text }}</div>
            </article>
          </div>
        </section>
      </div>
    </template>
  </dialog>
</template>

<style scoped>
.compare { margin: auto; width: min(1320px,96vw); max-width: 96vw; height: 91dvh; max-height: 96dvh; padding: 0; color: var(--ink); background: var(--paper, #fffdf8); border: 1px solid var(--rule); border-radius: 18px; box-shadow: 0 24px 96px #14251b40; overflow: hidden; }
.compare[open] { display: flex; flex-direction: column; }
.compare::backdrop { background: #17271f66; backdrop-filter: blur(6px); }
header,.tools,.path { display: flex; align-items: center; gap: 9px; }
header { padding: 16px 22px; border-bottom: 1px solid var(--rule); }
h2 { flex: 1; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; font: 600 19px var(--font-display); margin: 0; }
.format,.path b { background: #e4eee4; color: #315a43; border-radius: 6px; font: 600 12px/1.6 sans-serif; padding: 3px 9px; }
button,input { padding: 6px 10px; color: inherit; background: #ffffffb0; border: 1px solid var(--rule); border-radius: 8px; font-size: 13px; }
button:hover { color: var(--brand); background: #edf5ee; }
button:disabled { opacity: .5; }
.warnings { background: #fcf0d9; color: #884d20; padding: 10px 20px; font-size: 13px; max-height: 12vh; overflow: auto; }
summary { cursor: pointer; }
.panes { display: grid; grid-template-columns: 1fr 1fr; flex: 1; min-height: 0; }
section { min-width: 0; min-height: 0; display: flex; flex-direction: column; }
section + section { border-left: 1px solid var(--rule); }
.tools { min-height: 54px; padding: 8px 18px; font-size: 13px; border-bottom: 1px solid var(--rule); }
.tools strong { margin-right: auto; white-space: nowrap; font-size: 15px; }
.tools input[type=search] { width: min(50%,195px); }
.number { width: 52px; padding: 6px 3px; text-align: center; }
.paper,.blocks { flex: 1; overflow: auto; overscroll-behavior: contain; padding: 18px; font-size: 15px; line-height: 1.85; }
.paper { background: #e8ebe5; }
canvas,.word { background: white; display: block; box-shadow: 0 4px 18px #23302012; }
.word { padding: 8%; overflow-wrap: anywhere; }
.word :deep(table) { border-collapse: collapse; font-size: 13px; width: 100%; }
.word :deep(td),.word :deep(th) { border: 1px solid #bbb; padding: 4px; }
.path { color: var(--brand); flex-wrap: wrap; font-size: 13px; margin-bottom: 8px; }
.blocks article + article { border-top: 1px solid var(--rule); margin-top: 18px; padding-top: 18px; }
.table-wrap { overflow-x: auto; border: 1px solid var(--rule); border-radius: 9px; }
.table-wrap table { width: 100%; border-collapse: collapse; font-size: 13px; }
.table-wrap td { padding: 6px 9px; min-width: 5em; border-bottom: 1px solid var(--rule); }
.table-wrap tr:first-child { background: #e4eee4; font-weight: 600; color: #315a43; }
.table-wrap tr:nth-child(even) { background: #ffffff70; }
.table-wrap tr:last-child td { border: 0; }
.text { white-space: pre-wrap; overflow-wrap: anywhere; }
.hint { padding: 20px; color: var(--ink-2); }
@media(max-width: 820px) {
  .panes { grid-template-columns: 1fr; grid-template-rows: 1fr 1fr; }
  .tools { padding: 6px 9px; gap: 6px; min-height: 44px; }
  .paper,.blocks { padding: 10px; }
  header { padding: 10px 14px; }
}
@media(prefers-reduced-motion: no-preference) {
  .compare[open] { animation: enter .22s ease-out; }
  @keyframes enter { from { opacity: 0; transform: translateY(9px); } }
}
</style>
