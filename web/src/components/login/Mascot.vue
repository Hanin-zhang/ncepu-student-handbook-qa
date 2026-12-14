<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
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

function target() {
  if (props.state === 'cover' || props.state === 'loading') return [0, 0]
  if (props.state === 'error') return [0, 7]
  if (props.state === 'success') return [0, -7]
  // 视线上限：水平 ±11、垂直 ±9，边缘由眼眶裁剪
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

// 每种姿势用相同的曲线段数，手臂可连续过渡。右臂复用镜像坐标。
const poses = {
  hip: 'M75 150 C56 159 19 177 20 202 C20 218 34 238 45 246 C52 251 57 247 56 238 C57 226 54 215 51 204 C54 200 63 200 69 202 Z',
  cover: 'M63 165 C51 156 31 138 43 112 C48 100 68 76 86 62 C108 43 140 72 118 100 C101 121 92 129 88 144 C84 159 75 170 63 165 Z',
  raised: 'M75 150 C53 143 45 132 40 114 C38 103 41 89 38 80 C34 60 4 65 5 91 C4 130 14 168 43 186 C55 193 64 197 69 202 Z',
  down: 'M75 150 C55 162 37 181 32 201 C28 216 27 236 30 249 C35 266 55 264 57 245 C58 230 56 219 58 211 C59 207 65 204 69 202 Z',
  wave: 'M75 150 C60 165 45 178 39 167 C34 157 40 144 40 132 C40 112 11 113 9 135 C4 171 10 198 36 202 C50 204 58 201 69 202 Z'
}
const arms = computed(() => {
  switch (props.state) {
    case 'cover': return [poses.cover, poses.cover]
    case 'success': return [poses.raised, poses.raised]
    case 'error': return [poses.down, poses.down]
    case 'sending': return [poses.hip, poses.wave]
    default: return [poses.hip, poses.hip]
  }
})

const mouth = computed(() => {
  switch (props.state) {
    case 'loading': return 'M144 119a6 7 0 1 0 12 0a6 7 0 1 0-12 0'
    case 'error': return 'M128 124Q150 109 172 124Q150 117 128 124'
    case 'success': return 'M124 115Q150 122 176 115Q150 148 124 115'
    case 'peek': return 'M130 117Q150 122 170 117Q150 129 130 117'
    default: return 'M120 117C145 120 155 121 180 117C150 125 149 125 120 117'
  }
})
</script>

<template>
  <div class="mascot" :class="[`st-${state}`, { 'no-motion': reduceMotion }]">
    <svg viewBox="0 0 300 360" width="300" height="360" role="img" aria-hidden="true">
      <defs>
        <!-- 头顶亮、下颌偏暖，腹部再加一层柔光。 -->
        <linearGradient id="mascot-gold" x2="0" y2="1">
          <stop stop-color="#fffba3"/>
          <stop offset=".22" stop-color="#fee780"/>
          <stop offset=".43" stop-color="#f1c35f"/>
          <stop offset=".57" stop-color="#ffdf7a"/>
          <stop offset=".8" stop-color="#f4c966"/>
          <stop offset="1" stop-color="#e9a94f"/>
        </linearGradient>
        <radialGradient id="mascot-cheeks" cx=".5" cy=".5" r=".5">
          <stop stop-color="#ffe480"/>
          <stop offset=".59" stop-color="#ecb959" stop-opacity=".48"/>
          <stop offset=".995" stop-color="#d99331" stop-opacity="0"/>
        </radialGradient>
        <radialGradient id="mascot-light">
          <stop stop-color="#fff093" stop-opacity=".65"/>
          <stop offset="1" stop-color="#fff198" stop-opacity="0"/>
        </radialGradient>
        <radialGradient id="mascot-shade">
          <stop stop-color="#b36220" stop-opacity=".55"/>
          <stop offset="1" stop-color="#ca7a20" stop-opacity="0"/>
        </radialGradient>
        <linearGradient id="mascot-leg">
          <stop stop-color="#efb858"/>
          <stop offset=".3" stop-color="#ffda72"/>
          <stop offset=".72" stop-color="#efb054"/>
          <stop offset="1" stop-color="#b86725"/>
        </linearGradient>
        <radialGradient id="mascot-arm" cx=".67" cy=".62" r=".64">
          <stop stop-color="#b56b29"/>
          <stop offset=".27" stop-color="#edb450"/>
          <stop offset=".6" stop-color="#f9d974"/>
          <stop offset="1" stop-color="#ffe885"/>
        </radialGradient>
        <linearGradient id="mascot-shoulder" gradientUnits="userSpaceOnUse" x1="55" x2="74">
          <stop stop-color="white"/>
          <stop offset="1" stop-color="white" stop-opacity="0"/>
        </linearGradient>
        <mask id="mascot-blend" maskUnits="userSpaceOnUse" x="0" y="0" width="150" height="300">
          <rect width="150" height="300" fill="url(#mascot-shoulder)"/>
        </mask>
        <linearGradient id="mascot-palm" x2=".6" y2="1">
          <stop stop-color="#fff29b"/>
          <stop offset=".57" stop-color="#ffda68"/>
          <stop offset="1" stop-color="#da9133"/>
        </linearGradient>
        <radialGradient id="mascot-eye" cy=".54" r=".55">
          <stop offset=".45" stop-color="#fffedb"/>
          <stop offset=".77" stop-color="#f1efa0"/>
          <stop offset=".95" stop-color="#b9a445"/>
          <stop offset="1" stop-color="#786222"/>
        </radialGradient>
        <clipPath id="mascot-eye-mask"><ellipse rx="17" ry="21"/></clipPath>
        <path id="mascot-body" d="M150 24
          C111 24 83 45 76 77 C69 111 72 139 60 153
          C54 163 59 182 59 198 C56 220 51 238 57 258
          C67 297 99 306 150 306 C201 306 233 297 243 258
          C249 238 244 220 241 198 C241 182 246 163 240 153
          C228 139 231 111 224 77 C217 45 189 24 150 24Z"/>
        <clipPath id="mascot-silhouette"><use href="#mascot-body"/></clipPath>
      </defs>

      <ellipse class="shadow" cx="150" cy="330" rx="126" ry="16" fill="url(#mascot-shade)"/>
      <g class="rig">
        <g v-for="side in [0, 1]" :key="side" :transform="side ? 'translate(300 0) scale(-1 1)' : undefined">
          <path d="M57 255C63 277 66 271 67 292L68 319Q68 333 98 333
            C131 333 131 329 131 316L131 283Z" fill="url(#mascot-leg)"/>
          <ellipse cx="101" cy="332" rx="35" ry="4" fill="url(#mascot-shade)"/>
        </g>

        <use href="#mascot-body" fill="url(#mascot-gold)"/>
        <g clip-path="url(#mascot-silhouette)">
          <ellipse cx="150" cy="130" rx="87" ry="80" fill="url(#mascot-cheeks)"/>
          <ellipse cx="150" cy="163" rx="73" ry="41" fill="url(#mascot-shade)" opacity=".43"/>
          <ellipse cx="150" cy="215" rx="94" ry="73" fill="url(#mascot-light)"/>
          <ellipse cx="150" cy="310" rx="84" ry="18" fill="url(#mascot-shade)" opacity=".55"/>
          <ellipse v-for="x in [55,245]" :key="x" :cx="x" cy="219" rx="18" ry="58" fill="url(#mascot-shade)"/>
        </g>

        <g v-for="side in [0, 1]" :key="side" class="eye"
          :transform="side ? 'translate(197 81) rotate(-20)' : 'translate(103 81) rotate(20)'">
          <ellipse rx="23" ry="27" cy="-2" fill="url(#mascot-shade)"/>
          <ellipse rx="17.5" ry="21.2" fill="url(#mascot-eye)" stroke="#73581f" stroke-width=".85"/>
          <g clip-path="url(#mascot-eye-mask)">
            <g :transform="`rotate(${side ? 20 : -20}) translate(${px} ${py + 1}) rotate(${side ? -20 : 20})`">
              <ellipse rx="12.1" ry="14.4" fill="#0a0806"/>
              <ellipse :cx="side ? -4 : 4" cy="-9" rx="3.2" ry="2.5" fill="#fff" opacity=".53"/>
            </g>
            <ellipse class="lid" rx="19" ry="23" :style="{ transform: `scaleY(${lid})` }"/>
          </g>
        </g>

        <path :d="mouth" fill="#612c16" stroke="#612c16" stroke-width=".95" stroke-linejoin="round"/>
        <path v-if="state === 'error'" fill="#72c6d9" d="M216 91Q232 113 216 114Q200 113 216 91Z"/>

        <g v-for="side in [0, 1]" :key="side" class="arm"
          :transform="side ? 'translate(300 0) scale(-1 1)' : undefined">
          <path class="hand" :d="arms[side]"
            :mask="state === 'cover' ? undefined : 'url(#mascot-blend)'"
            :fill="arms[side] === poses.hip ? 'url(#mascot-arm)' : 'url(#mascot-palm)'"/>
        </g>

        <g v-if="state === 'sending'" class="envelope" transform="translate(250 100)">
          <rect width="38" height="26" rx="4"/>
          <path d="M2 3L19 16L36 3"/>
        </g>
        <g v-if="state === 'success'" class="sparkles">
          <circle cx="48" cy="55" r="6"/>
          <circle cx="246" cy="53" r="5"/>
          <circle cx="30" cy="30" r="3.5"/>
          <circle cx="265" cy="24" r="4"/>
        </g>
      </g>
    </svg>
  </div>
</template>

<style scoped>
.mascot { width: clamp(92px, 9vw, 120px); flex: none; perspective: 700px; }
.mascot svg { width: 100%; height: auto; display: block; overflow: visible; }
@media (max-width: 370px) { .mascot { width: 76px; } }
.shadow { transform-origin: 150px 330px; transition: transform 240ms ease; }
.lid {
  fill: #ffd26f;
  transform-box: fill-box;
  transform-origin: top center;
  transition: transform 140ms ease;
}
.hand { transition: d 280ms cubic-bezier(.16, 1, .3, 1); }
.st-cover .hand { filter: drop-shadow(0 4px 3px #97461050); }
.envelope rect { fill: #ffffff; stroke: #155944; stroke-width: 2; }
.envelope path { fill: none; stroke: #155944; stroke-width: 2; }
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
  from { transform: translate(250px, 100px); opacity: 1; }
  to { transform: translate(330px, 96px); opacity: 0; }
}
@keyframes pop {
  from { transform: scale(0.3); opacity: 0; }
  60% { transform: scale(1.2); opacity: 1; }
  to { transform: scale(0.8); opacity: 0; }
}

.no-motion .hand, .no-motion .lid { transition: none; }
.no-motion .rig,
.no-motion .envelope,
.no-motion .sparkles circle,
.no-motion .shadow {
  animation: none !important;
}

@media (prefers-reduced-motion: reduce) {
  .hand, .lid { transition: none; }
  .st-idle .rig, .st-loading .rig, .st-success .rig, .st-sending .envelope, .st-success .sparkles circle {
    animation: none !important;
  }
}
</style>
