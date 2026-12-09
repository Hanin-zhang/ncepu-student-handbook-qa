import { onBeforeUnmount, ref } from 'vue'

/** 发送验证码倒计时；可被服务端 429 的 retryAfterSeconds 覆盖。 */
export function useCountdown(defaultSeconds = 60) {
  const remaining = ref(0)
  let timer: number | undefined

  function stop() {
    window.clearInterval(timer)
    timer = undefined
    remaining.value = 0
  }

  function start(seconds = defaultSeconds) {
    stop()
    remaining.value = Math.max(1, Math.round(seconds))
    timer = window.setInterval(() => {
      remaining.value -= 1
      if (remaining.value <= 0) stop()
    }, 1000)
  }

  onBeforeUnmount(stop)

  return { remaining, start, stop, running: () => remaining.value > 0 }
}
