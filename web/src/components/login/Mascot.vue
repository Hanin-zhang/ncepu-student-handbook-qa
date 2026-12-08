<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import type { MascotState } from '@/composables/useMascotState'

const props = defineProps<{
  state: MascotState
  pointerX: number
  pointerY: number
  reduceMotion?: boolean
}>()

/** 瞳孔当前偏移（rAF 里向目标 lerp，保证柔和）。 */
const px = ref(0)
const py = ref(0)
let raf = 0

const followEnabled = computed(() => props.state !== 'cover' && props.state !== 'loading')

function target() {
  if (props.state === 'cover' || props.state === 'loading') return [0, 0]
  if (props.state === 'error') return [0, 7]
  if (props.state === 'success') return [0, -7]
  // 视线上限：水平 ±11、垂直 ±9（瞳孔半径 12，眼白半径 24，不出眼白）
  const maxX = 11
  const maxY = 9
  // 靠近页面边缘时衰减到 60%，避免“瞪向屏幕外”
  const edge = 1 - 0.4 * Math.max(Math.abs(props.pointerX), Math.abs(props.pointerY))
  return [props.pointerX * maxX * edge, props.pointerY * maxY * edge]
}

function tick() {
  const [tx, ty] = target()
  px.value += (tx - px.value) * 0.18
  py.value += (ty - py.value) * 0.18
  raf = requestAnimationFrame(tick)
}
onMounted(() => (raf = requestAnimationFrame(tick)))
onBeforeUnmount(() => cancelAnimationFrame(raf))

/** 眼睑开合：0 睁开，1 闭合。 */
const lid = computed(() => {
  if (props.state === 'cover') return 1
  if (props.state === 'error') return 0.55
  return 0
})

/** 手的位置（状态驱动，CSS transition 负责平滑）。 */
const hands = computed(() => {
  switch (props.state) {
    case 'cover':
      return { l: [112, 168], r: [188, 168], s: 1.18, rot: 0 }
    case 'success':
      return { l: [64, 96], r: [236, 96], s: 1, rot: 22 }
    case 'error':
      return { l: [58, 262], r: [242, 262], s: 1, rot: 0 }
    case 'sending':
      return { l: [62, 236], r: [244, 150], s: 1, rot: -18 }
    default:
      return { l: [62, 236], r: [238, 236], s: 1, rot: 0 }
  }
})

const mouth = computed(() => {
  switch (props.state) {
    case 'loading':
      return 'M142 232 a8 8 0 1 0 16 0 a8 8 0 1 0 -16 0' // 小圆嘴
    case 'error':
      return 'M132 238 q18 -10 36 0' // 下撇嘴
    case 'success':
      return 'M126 228 q24 22 48 0 z' // 大笑
    case 'peek':
      return 'M138 232 q12 8 24 0'
    default:
      return 'M134 230 q16 12 32 0'
  }
})

const showSparkles = computed(() => props.state === 'success')
const showSweat = computed(() => props.state === 'error')
const showEnvelope = computed(() => props.state === 'sending')

watch(() => props.state, () => {
  // 状态切换无需额外处理：位移/旋转交给 CSS transition，瞳孔交给 rAF
})
</script>

<template>
  <div class="mascot" :class="[`st-${state}`, { 'no-motion': reduceMotion }]">
    <svg viewBox="0 0 300 360" width="300" height="360" role="img" aria-hidden="true">
      <ellipse class="shadow" cx="150" cy="338" rx="70" ry="9" />

      <g class="rig">
        <!-- 脚 -->
        <ellipse class="foot" cx="118" cy="326" rx="24" ry="13" />
        <ellipse class="foot" cx="182" cy="326" rx="24" ry="13" />

        <!-- 身体 -->
        <ellipse class="body" cx="150" cy="200" rx="92" ry="104" />
        <ellipse class="belly" cx="150" cy="236" rx="58" ry="60" />
        <ellipse class="cheek" cx="92" cy="198" rx="14" ry="9" />
        <ellipse class="cheek" cx="208" cy="198" rx="14" ry="9" />

        <!-- 眼睛 -->
        <g class="eyes">
          <circle class="sclera" cx="116" cy="166" r="24" />
          <circle class="sclera" cx="184" cy="166" r="24" />
          <g :transform="`translate(${px} ${py})`">
            <circle class="pupil" cx="116" cy="166" r="12" />
            <circle class="pupil" cx="184" cy="166" r="12" />
            <circle class="glint" cx="112" cy="162" r="3.6" />
            <circle class="glint" cx="180" cy="162" r="3.6" />
          </g>
          <ellipse class="lid" cx="116" cy="166" rx="25" ry="25" :style="{ transform: `scaleY(${lid})` }" />
          <ellipse class="lid" cx="184" cy="166" rx="25" ry="25" :style="{ transform: `scaleY(${lid})` }" />
        </g>

        <!-- 嘴 -->
        <path class="mouth" :d="mouth" />

        <!-- 汗滴 -->
        <path v-if="showSweat" class="sweat" d="M206 112 q10 16 0 22 q-10 -6 0 -22 z" />

        <!-- 手 -->
        <ellipse
          class="hand"
          cx="0" cy="0" rx="26" ry="22"
          :transform="`translate(${hands.l[0]} ${hands.l[1]}) rotate(${hands.rot}) scale(${hands.s})`"
        />
        <ellipse
          class="hand"
          cx="0" cy="0" rx="26" ry="22"
          :transform="`translate(${hands.r[0]} ${hands.r[1]}) rotate(${-hands.rot}) scale(${hands.s})`"
        />

        <!-- 投递验证码的小信封 -->
        <g v-if="showEnvelope" class="envelope" transform="translate(236 128)">
          <rect x="0" y="0" width="34" height="24" rx="4" />
          <path d="M2 3 L17 14 L32 3" />
        </g>

        <!-- 成功星点 -->
        <g v-if="showSparkles" class="sparkles">
          <circle cx="60" cy="120" r="5" />
          <circle cx="240" cy="112" r="4" />
          <circle cx="44" cy="200" r="3.5" />
          <circle cx="256" cy="196" r="4.5" />
          <circle cx="96" cy="70" r="3.5" />
          <circle cx="206" cy="64" r="4" />
        </g>
      </g>
    </svg>
  </div>
</template>

<style scoped>
.mascot { width: 300px; height: 360px; perspective: 700px; }
.shadow { fill: rgba(15, 23, 42, 0.12); transform-origin: 150px 338px; transition: transform 240ms ease; }
.body { fill: #ffd26f; }
.belly { fill: #ffe9ad; opacity: 0.75; }
.foot { fill: #f4c64f; }
.cheek { fill: #ffb59a; opacity: 0.55; }
.sclera { fill: #ffffff; }
.pupil { fill: #2a1e08; }
.glint { fill: #ffffff; opacity: 0.9; }
.lid {
  fill: #ffd26f;
  transform-box: fill-box;
  transform-origin: top center;
  transition: transform 140ms ease;
}
.mouth { fill: none; stroke: #2a1e08; stroke-width: 4; stroke-linecap: round; stroke-linejoin: round; }
.sweat { fill: #7dd3c0; }
.hand { fill: #ffd26f; stroke: #e9be5a; stroke-width: 2; transition: transform 280ms cubic-bezier(0.16, 1, 0.3, 1); }
.envelope rect { fill: #ffffff; stroke: #4d6bfe; stroke-width: 2; }
.envelope path { fill: none; stroke: #4d6bfe; stroke-width: 2; }
.sparkles circle { fill: #ff9f5a; }

/* 整体动作：默认平滑过渡，特定状态用关键帧 */
.rig { transform-origin: 150px 300px; transition: transform 240ms cubic-bezier(0.65, 0, 0.35, 1); }

.st-idle .rig { animation: sway 3.2s ease-in-out infinite; }
.st-peek .rig { transform: translateY(2px) rotate(6deg); }
.st-error .rig { transform: translateY(6px) rotate(-4deg); }
.st-error .shadow { transform: scaleX(0.92); }
.st-cover .rig { transform: translateY(1px); }
.st-loading .rig { animation: spin 2.4s linear infinite, bob 1.2s ease-in-out infinite; }
.st-success .rig { animation: jump 720ms cubic-bezier(0.34, 1.56, 0.64, 1) 1; }
.st-success .shadow { animation: shadow-jump 720ms ease 1; }
.st-sending .envelope { animation: fly 600ms ease-out 1; }
.st-success .sparkles circle { animation: pop 700ms ease-out 1; transform-box: fill-box; transform-origin: center; }

@keyframes sway {
  0%, 100% { transform: rotate(-2.5deg); }
  50% { transform: rotate(2.5deg); }
}
@keyframes spin {
  from { transform: rotateY(0deg); }
  to { transform: rotateY(360deg); }
}
@keyframes bob {
  0%, 100% { translate: 0 0; }
  50% { translate: 0 -3px; }
}
@keyframes jump {
  0% { transform: translateY(0) scale(1, 1); }
  12% { transform: translateY(4px) scale(1.04, 0.94); }
  45% { transform: translateY(-26px) scale(0.97, 1.05); }
  75% { transform: translateY(0) scale(1.03, 0.97); }
  100% { transform: translateY(0) scale(1, 1); }
}
@keyframes shadow-jump {
  0%, 100% { transform: scaleX(1); opacity: 1; }
  45% { transform: scaleX(0.7); opacity: 0.6; }
}
@keyframes fly {
  from { transform: translate(236px, 128px); opacity: 1; }
  to { transform: translate(330px, 96px); opacity: 0; }
}
@keyframes pop {
  from { transform: scale(0.3); opacity: 0; }
  60% { transform: scale(1.2); opacity: 1; }
  to { transform: scale(0.8); opacity: 0; }
}

.no-motion .rig,
.no-motion .envelope,
.no-motion .sparkles circle,
.no-motion .shadow {
  animation: none !important;
}

@media (prefers-reduced-motion: reduce) {
  .st-idle .rig, .st-loading .rig, .st-success .rig, .st-sending .envelope, .st-success .sparkles circle {
    animation: none !important;
  }
}
</style>
