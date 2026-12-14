<script setup lang="ts">
import { computed, nextTick, ref } from 'vue'
import { useAuthStore } from '@/stores/auth'
import entries from '@/excerpts.json'

const auth = useAuthStore()
const guide = ref<HTMLDialogElement>()
const field = ref<HTMLInputElement>()
const faq = ref<HTMLElement>()
const topics = [
  { name: '学籍与考试', hint: '转专业 · 缓考 · 补考' },
  { name: '奖助学金', hint: '国奖 · 助学金 · 勤工助学' },
  { name: '校园生活', hint: '借阅 · 住宿 · 退宿' },
  { name: '毕业与学位', hint: '毕业 · 结业 · 证书' }
]
const query = ref('')
const keyword = ref('')
const topic = ref<number | null>(null)
const batch = ref(0)
const expanded = ref('')
const suggestions = ['转专业', '国家奖学金', '缓考', '借阅']
const visible = computed(() => {
  if (keyword.value) {
    const words = keyword.value.split(/\s+/)
    return entries.filter(item => {
      const content = [topics[item.topic].name, item.question, item.source, item.clause, item.quote].join(' ')
      return words.every(word => content.includes(word))
    })
  }
  if (topic.value !== null) return entries.filter(entry => entry.topic === topic.value)
  return entries.slice(batch.value * 4, batch.value * 4 + 4)
})

async function search(text: string) {
  if (!text.trim()) return field.value?.focus()
  topic.value = null
  query.value = keyword.value = text.trim()
  expanded.value = visible.value.length === 1 ? visible.value[0].question : ''
  await nextTick()
  faq.value?.scrollIntoView({ block: 'start' })
}

async function filter(index: number | null) {
  query.value = keyword.value = ''
  topic.value = topic.value === index ? null : index
  expanded.value = ''
  await nextTick()
  faq.value?.scrollIntoView({ block: 'nearest' })
}

function more() {
  expanded.value = ''
  batch.value = (batch.value + 1) % Math.ceil(entries.length / 4)
}
</script>

<template>
  <div class="home" id="home">
    <header class="container">
      <a class="brand" href="#home"><img src="/handbook.svg" alt="" />华电手册助手</a>
      <nav aria-label="主导航">
        <a href="#home" aria-current="page">首页</a>
        <a href="#topics">手册速查</a>
        <button @click="guide?.showModal()">使用指南</button>
      </nav>
      <RouterLink class="login" :to="auth.isAuthed ? '/chat' : '/login'">
        {{ auth.isAuthed ? '进入对话' : '登录' }}
        <svg viewBox="0 0 24 24"><path d="M4 12h16m-7-7 7 7-7 7"/></svg>
      </RouterLink>
    </header>

    <main>
      <section class="hero">
        <div class="container">
          <div class="kicker">NCEPU STUDENT HANDBOOK</div>
          <h1>学生手册，<span>随问随查<svg viewBox="0 0 250 16" preserveAspectRatio="none">
            <path fill="#e8b351" stroke="none" d="M1 11Q104 -6 244 6L249 9Q97 3 4 16ZM42 15Q126 5 219 11Q116 9 42 15"/>
          </svg></span></h1>
          <p>关于华北电力大学的校园生活，从手册里找答案。</p>
          <form @submit.prevent="search(query)">
            <svg viewBox="0 0 24 24"><path d="M10 3Q10 12 2 12Q10 12 10 21Q10 12 18 12Q10 12 10 3ZM19 2v6m-3-3h6"/></svg>
            <input ref="field" v-model="query" maxlength="50" required aria-label="搜索精选条文"
              placeholder="输入关键词，搜索精选手册条文" />
            <button class="submit" type="submit">查询<svg viewBox="0 0 24 24"><circle cx="10" cy="10" r="7"/><path d="m15 15 6 6"/></svg></button>
          </form>
          <div class="suggestions">
            <span>试试搜</span>
            <button v-for="item in suggestions" :key="item" @click="search(item)">{{ item }}</button>
          </div>
        </div>
      </section>

      <div class="container library">
        <section id="topics">
          <h2>手册速查</h2>
          <div class="topics">
            <button v-for="(item, i) in topics" :key="item.name" :aria-pressed="topic === i" @click="filter(i)">
              <strong>{{ item.name }}</strong>
              <span>{{ item.hint }}</span>
              <svg viewBox="0 0 24 24"><path d="M3 12h18m-6-6 6 6-6 6"/></svg>
            </button>
          </div>
        </section>

        <section ref="faq" class="faq">
          <div class="heading">
            <h2>{{ keyword ? '查询结果' : topic === null ? '常见问题' : topics[topic].name }}</h2>
            <button v-if="!keyword && topic === null" @click="more">
              <svg viewBox="0 0 24 24"><path d="M3 10a9 9 0 0 1 15-5l3 3m0-6v6h-6m6 6a9 9 0 0 1-15 5l-3-3m0 6v-6h6"/></svg>换一批
            </button>
            <button v-else @click="filter(null)">返回常见问题</button>
          </div>
          <p v-if="keyword" class="summary">“{{ keyword }}” 匹配到 {{ visible.length }} 条摘录<span v-if="!visible.length">，试试更短的关键词，或登录后向助手提问。</span></p>
          <article v-for="item in visible" :key="item.question">
            <button class="row" :aria-expanded="expanded === item.question"
              @click="expanded = expanded === item.question ? '' : item.question">
              <span>{{ topics[item.topic].name }}</span>{{ item.question }}
              <svg viewBox="0 0 24 24"><path d="m6 9 6 6 6-6"/></svg>
            </button>
            <div v-if="expanded === item.question" class="answer">
              <blockquote>{{ item.quote }}</blockquote>
              <small>摘自《{{ item.source }}》{{ item.clause }}</small>
              <RouterLink to="/chat">进入对话 ↗</RouterLink>
            </div>
          </article>
        </section>
      </div>
    </main>

    <footer class="container">
      <span>手册摘录仅供参考，具体办理要求以学校最新通知为准。</span>
      <button @click="guide?.showModal()">使用指南</button>
      <a href="#home">回到顶部 ↑</a>
    </footer>

    <dialog ref="guide" aria-labelledby="guide-title" @click.self="guide?.close()">
      <div>
        <h2 id="guide-title">使用指南</h2>
        <h3>查条文</h3>
        <p>选择手册分类，展开问题就能看到原文摘录和对应条款，无需登录。这里收录的是精选条文。</p>
        <h3>问具体情况</h3>
        <p>登录后进入对话，输入具体问题并发送。查看回答下方的引用，核对适用范围。</p>
        <h3>接着问，或记住偏好</h3>
        <p>同一对话可以直接追问。要跨对话沿用回答偏好，请在两个对话中都开启「长期记忆」，并明确告诉助手，例如「请记住，以后用要点回答」。</p>
        <button class="submit" @click="guide?.close()">知道了</button>
      </div>
    </dialog>
  </div>
</template>

<style scoped src="./home.css"></style>
