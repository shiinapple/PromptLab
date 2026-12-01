<script setup lang="ts">
import { ref } from 'vue'
import { t } from '../i18n/locale'
import Dialog from '../ui/Dialog.vue'
import { SETUP_COMMAND } from './manualCommand'

// 手动运行全部用例：在自己的终端里运行命令，再把终端打印的全部内容粘贴回来一次判题。
// 命令不含 Key；Key 通过“设置 API Key”的一次性命令保存在本机配置文件里。
defineProps<{ command: string; pasted: string; busy: boolean; error: string | null }>()
defineEmits<{ copyCommand: []; 'update:pasted': [value: string]; grade: [] }>()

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
  <section class="manual" :aria-label="t('终端运行', 'Terminal run')">
    <div class="step">
      <h4>{{ t('1. 复制命令，在终端运行', '1. Copy the command and run it in your terminal') }}</h4>
      <p class="help">{{ t('命令会按顺序调用模型，全部结束后在终端打印一段 JSON。第一次使用前先设置 API Key。',
        'The command calls the model in order and prints JSON when done. Set your API key before the first run.') }}</p>
      <div class="actions">
        <button type="button" :disabled="busy || !command" @click="$emit('copyCommand')">{{ t('复制命令', 'Copy command') }}</button>
        <button type="button" :aria-expanded="setupOpen" @click="setupOpen = true">{{ t('设置 API Key', 'Set API key') }}</button>
      </div>
      <details>
        <summary>{{ t('查看命令', 'Show command') }}</summary>
        <pre id="manual-command">{{ command }}</pre>
      </details>
    </div>
    <div class="step">
      <h4>{{ t('2. 粘贴全部输出', '2. Paste all outputs') }}</h4>
      <textarea id="manual-pasted" :value="pasted" rows="6" :disabled="busy" spellcheck="false" :aria-label="t('粘贴全部输出', 'Paste all outputs')"
        @input="$emit('update:pasted', ($event.target as HTMLTextAreaElement).value)" />
      <p v-if="error" class="field-error" role="alert" id="manual-output-error">{{ error }}</p>
    </div>
    <div class="actions">
      <button id="grade-all" type="button" class="primary" :disabled="busy || !pasted.trim()" @click="$emit('grade')">
        {{ t('全部判题', 'Grade all') }}
      </button>
    </div>
    <Dialog v-if="setupOpen" width="640px" @close="setupOpen = false">
      <h2>{{ t('设置 API Key', 'Set API key') }}</h2>
      <p class="help">{{ t('在终端里粘贴并运行下面的命令。终端会依次询问 Key、模型 ID 和接口地址；Key 只在终端输入，保存到你电脑的 ~/.config/promptlab/env（只有你能读），网页不会接触它。',
        'Paste and run this command in your terminal. It asks for the key, model ID and endpoint. The key is typed in the terminal and saved to ~/.config/promptlab/env (readable only by you); the page never sees it.') }}</p>
      <pre class="setup">{{ SETUP_COMMAND }}</pre>
      <div class="actions">
        <button type="button" class="primary" @click="copySetup">{{ setupCopied ? t('已复制', 'Copied') : t('复制设置命令', 'Copy setup command') }}</button>
        <button type="button" @click="setupOpen = false">{{ t('关闭', 'Close') }}</button>
      </div>
    </Dialog>
  </section>
</template>

<style scoped>
.manual { display: grid; gap: 14px; margin: 12px 0; }
.step h4 { margin: 0 0 4px; font-size: 13px; font-weight: 600; }
.step textarea { width: 100%; font-family: var(--mono); font-size: 12px; }
.setup { white-space: pre-wrap; word-break: break-all; font-size: 11.5px; max-height: 260px; overflow: auto; }
</style>
