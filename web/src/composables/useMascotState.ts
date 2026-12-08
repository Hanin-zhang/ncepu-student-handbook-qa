import { computed, reactive, ref } from 'vue'

export type MascotState =
  | 'idle'      // 眨眼 + 轻微摇摆
  | 'follow'    // 眼球跟随鼠标
  | 'peek'      // 看向输入框（歪头）
  | 'cover'     // 捂眼（密码框）
  | 'sending'   // 投递验证码
  | 'loading'   // 转圈等待
  | 'error'     // 垂头委屈
  | 'success'   // 蹦跳欢呼

export type FocusField = 'account' | 'email' | 'code' | 'password' | 'confirm' | null

/**
 * 奶龙状态机。优先级：loading > success/error（瞬时） > cover > peek > sending > follow > idle
 * 眼球跟随是底层能力，除 cover / loading 外始终生效（由 Mascot 组件决定）。
 */
export function useMascotState() {
  const focus = ref<FocusField>(null)
  const flags = reactive({ sending: false, loading: false })
  const transient = ref<'error' | 'success' | null>(null)
  const pointerActive = ref(false)

  let timer: number | undefined

  const state = computed<MascotState>(() => {
    if (flags.loading) return 'loading'
    if (transient.value) return transient.value
    if (focus.value === 'password' || focus.value === 'confirm') return 'cover'
    if (focus.value) return 'peek'
    if (flags.sending) return 'sending'
    return pointerActive.value ? 'follow' : 'idle'
  })

  function flash(kind: 'error' | 'success', ms = 1200) {
    window.clearTimeout(timer)
    transient.value = kind
    timer = window.setTimeout(() => (transient.value = null), ms)
  }

  return {
    state,
    focus,
    flags,
    pointerActive,
    flashError: (ms?: number) => flash('error', ms),
    flashSuccess: (ms?: number) => flash('success', ms ?? 900)
  }
}
