<script setup lang="ts">
defineProps<{ disabled?: boolean; titlePlaceholder?: string; versionPlaceholder?: string }>()
const title = defineModel<string>('title', { required: true })
const version = defineModel<string>('version', { required: true })
</script>

<template>
  <div class="upload-fields">
    <label class="field">
      <span>标题</span>
      <input v-model="title" :disabled="disabled" maxlength="255"
             :placeholder="titlePlaceholder || '可选，默认使用不含扩展名的文件名'" />
    </label>
    <label class="field">
      <span>版本</span>
      <input v-model="version" :disabled="disabled" maxlength="32"
             :placeholder="versionPlaceholder || '可选，默认 v1'" />
    </label>
    <slot />
  </div>
</template>

<style scoped>
.upload-fields {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(200px, 100%), 1fr));
  gap: var(--s-3);
}
.upload-fields input { min-width: 0; }
</style>
