<script setup lang="ts">
import { ref } from 'vue'
import { t } from '../i18n/locale'
import { SETUP_COMMAND } from './manualCommand'

defineProps<{ command: string; pasted: string; busy: boolean; ready: boolean; error: string | null }>()
const emit = defineEmits<{
  copyCommand: []
  'update:pasted': [value: string]
  grade: []
}>()

const setupOpen = ref(false)
const setupCopied = ref(false)

async function copySetup() {
  try {
    await navigator.clipboard.writeText(SETUP_COMMAND)
    setupCopied.value = true
  } catch {
    setupCopied.value = false
  }
}
</script>

<template>
  <section class="manual">
    <div class="step">
      <h4>{{ t('1. 复制终端命令', '1. Copy the terminal command') }}</h4>
      <p class="help">{{ t('粘贴到终端运行。第一次使用前，先设置 API Key。', 'Paste it into your terminal and run it. Set your API key before the first run.') }}</p>
      <div class="actions">
        <button type="button" :disabled="busy || !command" @click="$emit('copyCommand')">{{ t('复制命令', 'Copy command') }}</button>
        <div class="setup-anchor">
          <button type="button" :aria-expanded="setupOpen" @click="setupOpen = !setupOpen">{{ t('设置 API Key', 'Set API key') }}</button>
          <div v-if="setupOpen" class="setup" role="dialog" :aria-label="t('设置 API Key', 'Set API key')">
            <p>{{ t('在终端里粘贴并运行下面的设置命令。Key 只在终端里输入，保存到本机，不经过网页。', 'Paste and run the setup command in your terminal. The key is typed in the terminal and saved on this machine only; it never goes through the web page.') }}</p>
            <pre>{{ SETUP_COMMAND }}</pre>
            <div class="actions">
              <button type="button" @click="copySetup">{{ setupCopied ? t('已复制', 'Copied') : t('复制设置命令', 'Copy setup command') }}</button>
              <button type="button" @click="setupOpen = false">{{ t('关闭', 'Close') }}</button>
            </div>
          </div>
        </div>
      </div>
    </div>
    <div class="step">
      <h4>{{ t('2. 粘贴全部输出', '2. Paste all outputs') }}</h4>
      <p class="help">{{ t('把终端输出的全部内容粘贴到这里。', 'Paste all of the terminal output here.') }}</p>
      <textarea :value="pasted" rows="8" :disabled="busy" spellcheck="false" :aria-label="t('全部输出', 'All outputs')"
        @input="$emit('update:pasted', ($event.target as HTMLTextAreaElement).value)" />
      <p v-if="error" class="error" role="alert" id="manual-output-error">{{ error }}</p>
    </div>
    <div class="actions">
      <button id="grade" type="button" class="primary" :disabled="busy || !ready" @click="$emit('grade')">
        {{ t('全部判题', 'Grade all') }}
      </button>
    </div>
  </section>
</template>

<style scoped>
.manual { display: grid; gap: 14px; }
.step h4 { margin: 0 0 4px; font-size: 13px; font-weight: 600; }
.step textarea { width: 100%; font-family: var(--mono); font-size: 12px; }
.error { margin: 6px 0 0; font-size: 12px; color: var(--danger, #b42318); }
.setup-anchor { position: relative; display: inline-block; }
.setup { position: absolute; top: calc(100% + 6px); left: 0; z-index: 10; width: min(520px, 90vw); background: var(--panel); border: 1px solid var(--line); border-radius: 8px; padding: 12px; box-shadow: 0 8px 24px #0002; }
.setup p { margin: 0 0 8px; font-size: 12px; color: var(--muted); }
.setup pre { white-space: pre-wrap; word-break: break-all; font-size: 11px; max-height: 240px; overflow: auto; margin: 0 0 8px; }
</style>
