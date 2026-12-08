<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'

const props = defineProps<{ reduceMotion?: boolean }>()
const canvas = ref<HTMLCanvasElement | null>(null)
let raf = 0
let lastDraw = 0

interface P { x: number; y: number; vx: number; vy: number; r: number; warm: boolean; a: number; pulse: number }

function create(w: number, h: number, count: number): P[] {
  const list: P[] = []
  for (let i = 0; i < count; i++) {
    list.push({
      x: Math.random() * w,
      y: Math.random() * h,
      vx: (Math.random() - 0.5) * 0.24,
      vy: (Math.random() - 0.5) * 0.24,
      r: 1 + Math.random(),
      warm: Math.random() < 0.8,
      a: 0.14 + Math.random() * 0.26,
      pulse: 4000 + Math.random() * 3000
    })
  }
  return list
}

onMounted(() => {
  const el = canvas.value
  if (!el) return
  const ctx = el.getContext('2d')
  if (!ctx) return

  const reduce = props.reduceMotion === true || window.matchMedia('(prefers-reduced-motion: reduce)').matches
  let w = (el.width = el.clientWidth)
  let h = (el.height = el.clientHeight)
  let particles = create(w, h, window.innerWidth < 640 ? 22 : 46)

  const onResize = () => {
    w = el.width = el.clientWidth
    h = el.height = el.clientHeight
    particles = create(w, h, window.innerWidth < 640 ? 22 : 46)
  }
  window.addEventListener('resize', onResize)

  const draw = (now: number) => {
    raf = requestAnimationFrame(draw)
    if (now - lastDraw < 33) return // 约 30fps
    lastDraw = now

    ctx.clearRect(0, 0, w, h)
    if (!reduce) {
      for (const p of particles) {
        p.x += p.vx
        p.y += p.vy
        if (p.x < 0 || p.x > w) p.vx *= -1
        if (p.y < 0 || p.y > h) p.vy *= -1
      }
    }
    // 连线：距离越近越明显
    for (let i = 0; i < particles.length; i++) {
      for (let j = i + 1; j < particles.length; j++) {
        const a = particles[i]
        const b = particles[j]
        const d = Math.hypot(a.x - b.x, a.y - b.y)
        if (d < 130) {
          ctx.strokeStyle = a.warm ? `rgba(245,185,74,${0.12 * (1 - d / 130)})` : `rgba(77,107,254,${0.12 * (1 - d / 130)})`
          ctx.beginPath()
          ctx.moveTo(a.x, a.y)
          ctx.lineTo(b.x, b.y)
          ctx.stroke()
        }
      }
    }
    for (const p of particles) {
      const k = reduce ? 1 : 0.75 + 0.25 * Math.sin((now % p.pulse) / p.pulse * Math.PI * 2)
      ctx.fillStyle = p.warm ? `rgba(245,185,74,${p.a * k})` : `rgba(77,107,254,${p.a * k})`
      ctx.beginPath()
      ctx.arc(p.x, p.y, p.r, 0, Math.PI * 2)
      ctx.fill()
    }
  }
  raf = requestAnimationFrame(draw)

  onBeforeUnmount(() => {
    cancelAnimationFrame(raf)
    window.removeEventListener('resize', onResize)
  })
})

onBeforeUnmount(() => cancelAnimationFrame(raf))
</script>

<template>
  <canvas ref="canvas" class="particles" aria-hidden="true" />
</template>

<style scoped>
.particles { position: absolute; inset: 0; width: 100%; height: 100%; pointer-events: none; }
</style>
