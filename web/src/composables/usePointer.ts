import { onBeforeUnmount, onMounted, ref } from 'vue'

/**
 * 指针位置（归一化到 -1~1，0 为角色中心）+ 静止检测。
 * 静止超过 idleMs 视为 idle，奶龙进入眨眼摇摆。
 */
export function usePointer(idleMs = 1600) {
  const x = ref(0)
  const y = ref(0)
  const active = ref(false)

  let timer: number | undefined
  let lastMove = 0

  function onMove(e: PointerEvent) {
    x.value = (e.clientX / window.innerWidth) * 2 - 1
    y.value = (e.clientY / window.innerHeight) * 2 - 1
    active.value = true
    lastMove = Date.now()
    window.clearTimeout(timer)
    timer = window.setTimeout(() => (active.value = false), idleMs)
  }

  onMounted(() => {
    window.addEventListener('pointermove', onMove, { passive: true })
    // 每秒补一次判断，避免长时间无事件时状态卡住
    timer = window.setInterval(() => {
      if (active.value && Date.now() - lastMove > idleMs) active.value = false
    }, 500)
  })

  onBeforeUnmount(() => {
    window.removeEventListener('pointermove', onMove)
    window.clearTimeout(timer)
    window.clearInterval(timer)
  })

  return { x, y, active }
}
