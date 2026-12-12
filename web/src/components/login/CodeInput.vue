<script setup lang="ts">
import { computed, ref } from 'vue'

const props = defineProps<{ modelValue: string; length?: number; error?: boolean }>()
const emit = defineEmits<{ (e: 'update:modelValue', v: string): void; (e: 'complete', v: string): void }>()

const len = computed(() => props.length ?? 6)
const inputRef = ref<HTMLInputElement | null>(null)

const digits = computed(() => props.modelValue.padEnd(len.value, ' ').slice(0, len.value).split(''))

function onInput(e: Event) {
  const raw = (e.target as HTMLInputElement).value.replace(/\D/g, '').slice(0, len.value)
  emit('update:modelValue', raw)
  if (raw.length === len.value) emit('complete', raw)
}

function onPaste(e: ClipboardEvent) {
  const text = e.clipboardData?.getData('text') ?? ''
  const raw = text.replace(/\D/g, '').slice(0, len.value)
  if (raw) {
    e.preventDefault()
    emit('update:modelValue', raw)
    if (raw.length === len.value) emit('complete', raw)
  }
}

function focus() {
  inputRef.value?.focus()
}
defineExpose({ focus })
</script>

<template>
  <div class="code" :class="{ error }" @click="focus">
    <input
      ref="inputRef"
      class="real"
      type="text"
      inputmode="numeric"
      autocomplete="one-time-code"
      :maxlength="len"
      :value="modelValue"
      @input="onInput"
      @paste="onPaste"
    />
    <div v-for="(d, i) in digits" :key="i" class="box" :class="{ filled: d !== ' ', caret: i === modelValue.length }">
      {{ d === ' ' ? '' : '*' }}
    </div>
  </div>
</template>

<style scoped>
.code { position: relative; display: flex; gap: 8px; }
.real { position: absolute; inset: 0; opacity: 0; width: 100%; height: 100%; cursor: text; }
.box {
  width: 46px; height: 52px; border: 1px solid var(--border, #e6e8eb); border-radius: 10px;
  background: var(--input, #f7f8fa); display: grid; place-items: center;
  font-size: 20px; font-weight: 600; color: var(--text, #1f2329);
}
.box.filled { border-color: #ffd26f; background: #fff; }
.box.caret { border-color: #4d6bfe; }
.code.error .box { border-color: #e5484d; }
</style>
