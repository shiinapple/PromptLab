<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { t } from '../i18n/locale'

// 居中的窗口：半透明遮罩 + 卡片。点遮罩或按 Esc 关闭；打开时焦点进入窗口，关闭后由调用方还焦点。
withDefaults(defineProps<{
  /** 是否显示右上角的关闭按钮；内容自带关闭按钮时设为 false。 */
  closable?: boolean
  /** 窗口宽度上限。 */
  width?: string
}>(), { closable: true, width: '680px' })
const emit = defineEmits<{ close: [] }>()

const card = ref<HTMLElement>()
function onKey(event: KeyboardEvent) {
  if (event.key === 'Escape') emit('close')
}
onMounted(() => {
  document.addEventListener('keydown', onKey)
  if (!card.value?.contains(document.activeElement)) card.value?.focus()
})
onBeforeUnmount(() => document.removeEventListener('keydown', onKey))
</script>

<template>
  <div class="modal-backdrop" @click.self="emit('close')">
    <div ref="card" class="modal" role="dialog" aria-modal="true" tabindex="-1" :style="{ width: `min(${width}, 100%)` }">
      <button v-if="closable" type="button" class="modal-x" :aria-label="t('关闭', 'Close')" @click="emit('close')">×</button>
      <slot />
    </div>
  </div>
</template>
