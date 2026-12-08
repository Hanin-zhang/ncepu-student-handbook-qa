<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import ParticleField from '@/components/login/ParticleField.vue'
import Mascot from '@/components/login/Mascot.vue'
import CodeInput from '@/components/login/CodeInput.vue'
import { useAuthStore } from '@/stores/auth'
import { ApiError } from '@/api/client'
import { sendEmailCode } from '@/api/auth'
import { useMascotState } from '@/composables/useMascotState'
import { usePointer } from '@/composables/usePointer'
import { useCountdown } from '@/composables/useCountdown'

const auth = useAuthStore()
const router = useRouter()
const route = useRoute()

type Mode = 'password' | 'email' | 'register'
const mode = ref<Mode>('password')
const step = ref<1 | 2>(1)

const form = reactive({
  account: '',
  password: '',
  showPassword: false,
  remember: true,
  email: '',
  code: '',
  regUsername: '',
  regPassword: '',
  regConfirm: '',
  showRegPassword: false
})

const errors = reactive<Record<string, string | null>>({})
const globalError = ref<string | null>(null)
const toast = ref<string | null>(null)
const loading = ref(false)
const sending = ref(false)
const reduceMotion = ref(localStorage.getItem('campus_rag_reduce_motion') === '1')

const mascot = useMascotState()
const pointer = usePointer()
const countdown = useCountdown(60)

watch(() => pointer.active.value, (v) => (mascot.pointerActive.value = v))

const emailRegex = /^[^@\s]+@[^@\s]+\.[^@\s]+$/
const codeComplete = computed(() => form.code.length === 6)

function clearErrors() {
  for (const k of Object.keys(errors)) errors[k] = null
  globalError.value = null
}

function setFocus(field: Parameters<typeof mascot.focus.value>[0] | null) {
  mascot.focus.value = field as never
}

function fail(msg: string) {
  globalError.value = msg
  mascot.flashError()
}

function toggleMotion() {
  reduceMotion.value = !reduceMotion.value
  localStorage.setItem('campus_rag_reduce_motion', reduceMotion.value ? '1' : '0')
}

async function goAfterLogin() {
  mascot.flashSuccess(900)
  toast.value = '登录成功'
  const redirect = route.query.redirect as string | undefined
  await new Promise((r) => setTimeout(r, 650))
  router.replace(redirect || (auth.isAdmin ? '/admin/documents' : '/chat'))
}

// ---------------------------------------------------------------- 密码登录
async function submitPassword() {
  clearErrors()
  if (!form.account.trim()) errors.account = '请输入账号'
  if (!form.password) errors.password = '请输入密码'
  if (errors.account || errors.password) return mascot.flashError()

  loading.value = true
  mascot.flags.loading = true
  try {
    await auth.loginWithPassword(form.account.trim(), form.password, form.remember)
    await goAfterLogin()
  } catch (e) {
    fail(e instanceof ApiError ? e.message : '登录失败')
  } finally {
    loading.value = false
    mascot.flags.loading = false
  }
}

// ---------------------------------------------------------------- 邮箱验证码
async function onSendCode() {
  clearErrors()
  if (!emailRegex.test(form.email.trim())) {
    errors.email = '请输入正确的邮箱'
    return mascot.flashError()
  }
  sending.value = true
  mascot.flags.sending = true
  window.setTimeout(() => {
    mascot.flags.sending = false
    sending.value = false
  }, 1200)

  try {
    await sendEmailCode(form.email.trim())
    countdown.start(60)
    toast.value = '验证码已发送'
    window.setTimeout(() => (toast.value = null), 2000)
  } catch (e) {
    if (e instanceof ApiError && e.code === 1005) {
      countdown.start(e.retryAfterSeconds ?? 60)
      errors.code = e.message
    } else {
      fail(e instanceof ApiError ? e.message : '发送失败')
    }
    mascot.flashError()
  }
}

async function submitEmail() {
  clearErrors()
  if (!emailRegex.test(form.email.trim())) errors.email = '请输入正确的邮箱'
  if (!codeComplete.value) errors.code = '请输入 6 位验证码'
  if (errors.email || errors.code) return mascot.flashError()

  loading.value = true
  mascot.flags.loading = true
  try {
    const newUser = await auth.loginWithEmail(
      { email: form.email.trim(), code: form.code },
      form.remember
    )
    if (!newUser) toast.value = '该邮箱已注册，已为你直接登录'
    await goAfterLogin()
  } catch (e) {
    fail(e instanceof ApiError ? e.message : '登录失败')
  } finally {
    loading.value = false
    mascot.flags.loading = false
  }
}

// ---------------------------------------------------------------- 注册流程
function enterRegister() {
  clearErrors()
  mode.value = 'register'
  step.value = 1
  form.email = ''
  form.code = ''
}

function backToLogin() {
  clearErrors()
  mode.value = 'password'
}

function verifyAndContinue() {
  clearErrors()
  if (!emailRegex.test(form.email.trim())) errors.email = '请输入正确的邮箱'
  if (!codeComplete.value) errors.code = '请输入 6 位验证码'
  if (errors.email || errors.code) return mascot.flashError()
  // R-23 是一次性完成“校验+注册”，此处只做前端校验，不发请求
  step.value = 2
}

async function finishRegister(skip: boolean) {
  clearErrors()
  const payload: { email: string; code: string; username?: string; password?: string } = {
    email: form.email.trim(),
    code: form.code
  }
  if (!skip) {
    if (!form.regUsername.trim()) errors.regUsername = '请输入账号'
    else if (form.regUsername.trim().length > 64) errors.regUsername = '账号过长'
    if (form.regPassword.length < 8) errors.regPassword = '密码至少 8 位'
    if (form.regConfirm !== form.regPassword) errors.regConfirm = '两次输入的密码不一致'
    if (errors.regUsername || errors.regPassword || errors.regConfirm) return mascot.flashError()
    payload.username = form.regUsername.trim()
    payload.password = form.regPassword
  }

  loading.value = true
  mascot.flags.loading = true
  try {
    const newUser = await auth.loginWithEmail(payload, form.remember)
    if (!newUser) toast.value = '该邮箱已注册，已为你直接登录'
    await goAfterLogin()
  } catch (e) {
    if (e instanceof ApiError && e.code === 1001) {
      // 验证码错误/过期：退回第一步重新输入
      step.value = 1
      errors.code = e.message
      mascot.flashError()
    } else {
      fail(e instanceof ApiError ? e.message : '注册失败')
    }
  } finally {
    loading.value = false
    mascot.flags.loading = false
  }
}

onMounted(() => {
  if (auth.isAuthed) router.replace('/chat')
})
</script>

<template>
  <div class="page">
    <ParticleField :reduce-motion="reduceMotion" />

    <div class="card">
      <section class="left">
        <Mascot
          :state="mascot.state.value"
          :pointer-x="pointer.x.value"
          :pointer-y="pointer.y.value"
          :reduce-motion="reduceMotion"
        />
      </section>

      <section class="right">
        <h1 class="title">华电学生手册-QA</h1>
        <p class="sub">文档解析 · 向量检索 · 大模型问答</p>

        <template v-if="mode !== 'register'">
          <div class="entries">
            <button :class="{ active: mode === 'password' }" @click="mode = 'password'; clearErrors()">密码登录</button>
            <button :class="{ active: mode === 'email' }" @click="mode = 'email'; clearErrors()">邮箱登录</button>
          </div>

          <!-- 密码登录 -->
          <form v-if="mode === 'password'" class="form" @submit.prevent="submitPassword">
            <label class="field">
              <span>账号</span>
              <input
                v-model="form.account"
                :class="{ err: errors.account }"
                autocomplete="username"
                placeholder="请输入账号"
                @focus="setFocus('account')"
                @blur="setFocus(null)"
              />
              <em v-if="errors.account" class="msg">{{ errors.account }}</em>
            </label>

            <label class="field">
              <span>密码</span>
              <div class="pw">
                <input
                  v-model="form.password"
                  :type="form.showPassword ? 'text' : 'password'"
                  :class="{ err: errors.password }"
                  autocomplete="current-password"
                  placeholder="请输入密码"
                  @focus="setFocus('password')"
                  @blur="setFocus(null)"
                />
                <button type="button" class="eye" @click="form.showPassword = !form.showPassword">
                  {{ form.showPassword ? '隐藏' : '显示' }}
                </button>
              </div>
              <em v-if="errors.password" class="msg">{{ errors.password }}</em>
            </label>

            <label class="check"><input v-model="form.remember" type="checkbox" /> 记住我</label>

            <button class="primary" :disabled="loading">
              {{ loading ? '登录中…' : '登录' }}
            </button>
          </form>

          <!-- 邮箱登录 -->
          <form v-else class="form" @submit.prevent="submitEmail">
            <label class="field">
              <span>邮箱</span>
              <input
                v-model="form.email"
                :class="{ err: errors.email }"
                type="email"
                autocomplete="email"
                placeholder="name@example.com"
                @focus="setFocus('email')"
                @blur="setFocus(null)"
              />
              <em v-if="errors.email" class="msg">{{ errors.email }}</em>
            </label>

            <div class="field">
              <span>验证码</span>
              <CodeInput
                v-model="form.code"
                :error="!!errors.code"
                @complete="submitEmail"
                @focus="setFocus('code')"
              />
              <div class="send-row">
                <button type="button" class="send" :disabled="sending || countdown.running()" @click="onSendCode">
                  {{ countdown.running() ? `${countdown.remaining.value}s 后重发` : sending ? '发送中…' : '发送验证码' }}
                </button>
              </div>
              <em v-if="errors.code" class="msg">{{ errors.code }}</em>
            </div>

            <label class="check"><input v-model="form.remember" type="checkbox" /> 记住我</label>

            <button class="primary" :disabled="loading">{{ loading ? '登录中…' : '登录' }}</button>
          </form>

          <div class="register-row">
            <span class="muted">还没有账号？</span>
            <button class="link" @click="enterRegister">在此处注册</button>
          </div>
        </template>

        <!-- 注册流程 -->
        <template v-else>
          <div class="reg-head">
            <button class="link" @click="backToLogin">← 返回登录</button>
            <span class="muted">第 {{ step }} / 2 步</span>
          </div>

          <form v-if="step === 1" class="form" @submit.prevent="verifyAndContinue">
            <h2 class="step-title">注册 · 验证邮箱</h2>
            <label class="field">
              <span>邮箱</span>
              <input
                v-model="form.email"
                :class="{ err: errors.email }"
                type="email"
                placeholder="name@example.com"
                @focus="setFocus('email')"
                @blur="setFocus(null)"
              />
              <em v-if="errors.email" class="msg">{{ errors.email }}</em>
            </label>

            <div class="field">
              <span>验证码</span>
              <CodeInput v-model="form.code" :error="!!errors.code" @complete="verifyAndContinue" />
              <div class="send-row">
                <button type="button" class="send" :disabled="sending || countdown.running()" @click="onSendCode">
                  {{ countdown.running() ? `${countdown.remaining.value}s 后重发` : sending ? '发送中…' : '发送验证码' }}
                </button>
              </div>
              <em v-if="errors.code" class="msg">{{ errors.code }}</em>
            </div>

            <button class="primary" :disabled="loading">验证并继续</button>
          </form>

          <form v-else class="form" @submit.prevent="finishRegister(false)">
            <h2 class="step-title">设置账号（可跳过）</h2>
            <p class="muted hint">跳过则使用邮箱作为账号且不设置密码，之后可用验证码登录。</p>

            <label class="field">
              <span>账号</span>
              <input
                v-model="form.regUsername"
                :class="{ err: errors.regUsername }"
                placeholder="用于密码登录的账号"
                @focus="setFocus('account')"
                @blur="setFocus(null)"
              />
              <em v-if="errors.regUsername" class="msg">{{ errors.regUsername }}</em>
            </label>

            <label class="field">
              <span>密码</span>
              <div class="pw">
                <input
                  v-model="form.regPassword"
                  :type="form.showRegPassword ? 'text' : 'password'"
                  :class="{ err: errors.regPassword }"
                  placeholder="至少 8 位"
                  @focus="setFocus('password')"
                  @blur="setFocus(null)"
                />
                <button type="button" class="eye" @click="form.showRegPassword = !form.showRegPassword">
                  {{ form.showRegPassword ? '隐藏' : '显示' }}
                </button>
              </div>
              <em v-if="errors.regPassword" class="msg">{{ errors.regPassword }}</em>
            </label>

            <label class="field">
              <span>确认密码</span>
              <input
                v-model="form.regConfirm"
                :type="form.showRegPassword ? 'text' : 'password'"
                :class="{ err: errors.regConfirm }"
                placeholder="再输入一次"
                @focus="setFocus('confirm')"
                @blur="setFocus(null)"
              />
              <em v-if="errors.regConfirm" class="msg">{{ errors.regConfirm }}</em>
            </label>

            <div class="btn-row">
              <button class="primary" :disabled="loading">{{ loading ? '提交中…' : '完成注册' }}</button>
              <button type="button" class="ghost" :disabled="loading" @click="finishRegister(true)">跳过</button>
            </div>
          </form>
        </template>

        <p v-if="globalError" class="global-error">{{ globalError }}</p>
        <p v-if="toast" class="toast">{{ toast }}</p>
      </section>
    </div>

    <footer class="foot">
      © 2026 华电学生手册-QA · 内部系统 ·
      <button class="link" @click="toggleMotion">{{ reduceMotion ? '开启动效' : '减少动效' }}</button>
    </footer>
  </div>
</template>

<style scoped>
.page {
  position: relative; min-height: 100%; display: grid; place-items: center;
  background: #f7f8fa; padding: 24px; overflow: hidden;
}
.card {
  position: relative; z-index: 1; display: flex; width: min(920px, 92vw); min-height: 540px;
  background: #fff; border: 1px solid #e6e8eb; border-radius: 24px;
  box-shadow: 0 20px 50px rgba(15, 23, 42, 0.08); overflow: hidden;
  animation: card-in 420ms cubic-bezier(0.16, 1, 0.3, 1);
}
.left {
  flex: 0 0 45%; background: #f4f5f7; display: grid; place-items: center; padding: 24px;
}
.right { flex: 1; padding: 40px 56px; display: flex; flex-direction: column; justify-content: center; }
.title { margin: 0; font-size: 22px; font-weight: 600; color: #1f2329; }
.sub { margin: 6px 0 20px; font-size: 13px; color: #6b7280; }

.entries { display: flex; gap: 10px; margin-bottom: 18px; }
.entries button {
  flex: 1; height: 44px; border-radius: 12px; border: 1px solid #e6e8eb;
  background: transparent; color: #6b7280; font-size: 14px; font-weight: 600;
  transition: transform 120ms ease, background 120ms ease, border-color 120ms ease, color 120ms ease;
}
.entries button:hover { border-color: #ffd26f; }
.entries button.active { background: #ffd26f; border-color: #ffd26f; color: #2a1e08; transform: translateY(-1px); }

.form { display: flex; flex-direction: column; gap: 14px; animation: fade-up 240ms cubic-bezier(0.16, 1, 0.3, 1); }
.field { display: flex; flex-direction: column; gap: 6px; font-size: 13px; color: #6b7280; }
.field input {
  height: 46px; border-radius: 12px; border: 1px solid #e6e8eb; background: #f7f8fa;
  padding: 0 14px; font-size: 14px; color: #1f2329; transition: border-color 120ms ease, box-shadow 120ms ease;
}
.field input:focus { outline: none; border-color: #ffd26f; box-shadow: 0 0 0 3px rgba(255, 210, 111, 0.16); background: #fff; }
.field input.err { border-color: #e5484d; animation: shake 360ms ease; }
.pw { position: relative; display: flex; }
.pw input { flex: 1; padding-right: 64px; }
.eye { position: absolute; right: 8px; top: 9px; height: 28px; padding: 0 10px; border: none; background: transparent; color: #6b7280; font-size: 12px; }
.eye:hover { color: #ffd26f; }
.msg { font-style: normal; font-size: 12px; color: #e5484d; }
.check { display: flex; align-items: center; gap: 6px; font-size: 13px; color: #6b7280; }
.send-row { margin-top: 6px; }
.send { height: 36px; border-radius: 10px; font-size: 13px; }
.send:disabled { opacity: 0.6; }

.primary {
  height: 46px; border-radius: 12px; border: 1px solid #ffd26f; background: #ffd26f; color: #2a1e08;
  font-size: 15px; font-weight: 600; transition: transform 120ms ease, background 120ms ease;
}
.primary:hover:not(:disabled) { transform: translateY(-1px); background: #ffdc8a; color: #2a1e08; }
.primary:active:not(:disabled) { transform: translateY(0); background: #f5c65a; }
.primary:disabled { opacity: 0.7; }

.ghost { height: 46px; border-radius: 12px; border: 1px solid #e6e8eb; background: #fff; color: #6b7280; }
.btn-row { display: flex; gap: 10px; }
.btn-row .primary { flex: 1; }

.register-row { margin-top: 18px; padding-top: 14px; border-top: 1px solid #e6e8eb; text-align: center; font-size: 13px; }
.link { border: none; background: transparent; color: #4d6bfe; font-size: 13px; font-weight: 500; padding: 0; }
.link:hover { color: #ffd26f; text-decoration: underline; }

.reg-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 10px; font-size: 12px; }
.step-title { margin: 0; font-size: 16px; font-weight: 600; color: #1f2329; }
.hint { margin: -6px 0 2px; font-size: 12px; }

.global-error { margin: 12px 0 0; font-size: 13px; color: #e5484d; }
.toast { margin: 10px 0 0; font-size: 13px; color: #30a46c; }
.muted { color: #6b7280; }

.foot { position: relative; z-index: 1; margin-top: 18px; font-size: 12px; color: #6b7280; opacity: 0.85; }

@keyframes card-in { from { opacity: 0; transform: translateY(12px); } to { opacity: 1; transform: none; } }
@keyframes fade-up { from { opacity: 0; transform: translateY(6px); } to { opacity: 1; transform: none; } }
@keyframes shake {
  0%, 100% { transform: translateX(0); }
  20% { transform: translateX(-6px); }
  40% { transform: translateX(6px); }
  60% { transform: translateX(-4px); }
  80% { transform: translateX(4px); }
}

@media (max-width: 959px) {
  .card { width: min(720px, 92vw); }
  .right { padding: 32px 36px; }
}
@media (max-width: 639px) {
  .page { padding: 12px; }
  .card { flex-direction: column; min-height: auto; }
  .left { flex: 0 0 200px; padding: 8px; }
  .right { padding: 24px 20px; }
}
@media (prefers-reduced-motion: reduce) {
  .card, .form, .field input.err { animation: none; }
}
</style>
