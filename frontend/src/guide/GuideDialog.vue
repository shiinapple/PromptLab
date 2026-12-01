<script setup lang="ts">
import { computed, ref } from 'vue'
import Dialog from '../ui/Dialog.vue'
import ModelSettings from '../model/ModelSettings.vue'
import type { ConnectionStore } from '../model/connection'
import type { DirectTransport } from '../model/direct'
import { SETUP_COMMAND } from '../practice/manualCommand'
import { t } from '../i18n/locale'

// 新手引导：选一种运行方式 → 按步骤完成设置 → 开始新手教程。
// 路径一“连接模型”在网页里直接调用模型；路径二“手动运行”在自己的终端里调用模型，再把输出粘贴回来。
const props = defineProps<{ store: ConnectionStore; transport: DirectTransport; modelReady: boolean }>()
const emit = defineEmits<{ saved: []; useManual: []; close: [] }>()

type Step = 'choose' | 'connect' | 'manual'
const step = ref<Step>('choose')
const copied = ref(false)

const title = computed(() => step.value === 'choose' ? t('欢迎，先选一种运行方式', 'Welcome: pick how to run')
  : step.value === 'connect' ? t('连接模型', 'Connect a model') : t('手动运行', 'Manual run'))

function chooseManual() {
  emit('useManual')
  step.value = 'manual'
}

async function copySetup() {
  try {
    await navigator.clipboard.writeText(SETUP_COMMAND)
    copied.value = true
  } catch {
    copied.value = false
  }
}
</script>

<template>
  <Dialog :closable="false" width="760px" @close="emit('close')">
    <section class="guide" :aria-label="t('开始练习', 'Get started')">
      <header class="guide-head">
        <ol class="dots" :aria-label="t('进度', 'Progress')">
          <li :class="{ on: step === 'choose' }">1</li>
          <li :class="{ on: step !== 'choose' }">2</li>
        </ol>
        <h2>{{ title }}</h2>
        <button type="button" class="skip" @click="emit('close')">{{ t('关闭引导', 'Close guide') }}</button>
      </header>

      <div v-if="step === 'choose'" class="paths">
        <button type="button" class="path recommended" @click="step = 'connect'">
          <span class="badge">{{ t('推荐', 'Recommended') }}</span>
          <strong>{{ t('配置模型直连', 'Connect a model') }}</strong>
          <span>{{ t('选一个常用服务（如 DeepSeek），填上 API Key，网页里一键运行并判题。Key 只留在你的浏览器里。',
            'Pick a provider such as DeepSeek, add your API key, and run and grade in the page. The key stays in your browser.') }}</span>
        </button>
        <button type="button" class="path" @click="chooseManual">
          <strong>{{ t('使用手动运行', 'Use manual run') }}</strong>
          <span>{{ t('不想在网页里直接调用模型？在自己的终端里运行一段命令，把结果粘贴回来判题。',
            'Prefer not to call a model from the page? Run a command in your own terminal and paste the result back.') }}</span>
        </button>
      </div>

      <div v-else-if="step === 'connect'" class="connect">
        <ModelSettings :store="props.store" :transport="props.transport" embedded @saved="emit('saved')" @close="step = 'choose'" />
        <div class="foot">
          <button type="button" @click="step = 'choose'">{{ t('上一步', 'Back') }}</button>
          <button type="button" class="primary" :disabled="!modelReady" @click="emit('close')">{{ t('开始新手教程', 'Start the course') }}</button>
        </div>
      </div>

      <div v-else class="manual">
        <p class="lead">{{ t('如果不想在网页里直接调用模型，可以用“手动运行”：你在自己的电脑上执行一段命令，把结果粘贴回网页判题。',
          'If you do not want to call a model from the page, use manual run: run a command on your computer and paste the result back to grade it.') }}</p>
        <ol class="steps">
          <li>
            <strong>{{ t('第一次设置 Key', 'Set your key (first time only)') }}</strong>
            {{ t('在网页的测试区点“设置 API Key”，把弹出的命令粘贴到终端运行。终端会依次询问 Key、模型 ID 和接口地址。Key 只在终端输入，保存到你电脑的 ~/.config/promptlab/env（只有你能读），网页不会接触它。',
              'Click “Set API key” in the test area and run the command in your terminal. It asks for the key, model ID and endpoint. The key is typed in the terminal and saved to ~/.config/promptlab/env (readable only by you); the page never sees it.') }}
            <div class="inline-actions">
              <button type="button" @click="copySetup">{{ copied ? t('已复制', 'Copied') : t('复制设置命令', 'Copy setup command') }}</button>
              <span class="hint">{{ t('需要 macOS 自带的终端（zsh）和 python3。', 'Needs a zsh terminal (macOS) and python3.') }}</span>
            </div>
          </li>
          <li><strong>{{ t('复制命令', 'Copy the command') }}</strong>
            {{ t('点“复制命令”，粘贴到终端，回车运行。命令会按顺序调用模型，全部结束后在终端打印一段 JSON。', 'Click “Copy command”, paste it into the terminal and press Enter. It calls the model in order and prints JSON when done.') }}</li>
          <li><strong>{{ t('粘贴输出', 'Paste the output') }}</strong>
            {{ t('把终端打印的全部内容复制，粘贴到网页的“粘贴全部输出”框里。', 'Copy everything the terminal printed and paste it into “Paste all outputs”.') }}</li>
          <li><strong>{{ t('全部判题', 'Grade all') }}</strong>
            {{ t('点“全部判题”，每个用例的结果会显示在右下的测试区。', 'Click “Grade all”. Each case result appears in the test area.') }}</li>
        </ol>
        <p class="warn">{{ t('注意：运行会用你自己的 Key 调用模型，产生的费用由你承担。没有设置 Key 时命令会报错，回到第 1 步即可。',
          'Note: runs use your own key and are billed to you. Without a key the command fails; go back to step 1.') }}</p>
        <div class="foot">
          <button type="button" @click="step = 'choose'">{{ t('上一步', 'Back') }}</button>
          <button type="button" class="primary" @click="emit('close')">{{ t('开始新手教程', 'Start the course') }}</button>
        </div>
      </div>
    </section>
  </Dialog>
</template>

<style scoped>
.guide-head { display: flex; align-items: center; gap: 12px; margin-bottom: 18px; padding-bottom: 12px; border-bottom: 1px solid var(--line-soft); }
.guide-head h2 { flex: 1; font-size: 20px; margin: 0; }
.dots { display: flex; gap: 6px; margin: 0; padding: 0; list-style: none; }
.dots li { width: 24px; height: 24px; border-radius: 50%; display: grid; place-items: center; font-size: 12px; font-weight: 700; background: var(--line-soft); color: var(--muted); }
.dots li.on { background: var(--accent); color: var(--accent-ink); }
.skip { border: 0; background: none; color: var(--muted); height: auto; padding: 4px 6px; font-size: 13px; }
.skip:hover:not(:disabled) { color: var(--text); }
.paths { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 14px; }
.path { position: relative; height: auto; display: grid; gap: 8px; text-align: left; white-space: normal; padding: 18px; border-radius: 10px; border: 1px solid var(--line); background: var(--panel); font-size: 14px; line-height: 1.6; color: var(--muted); }
.path strong { font-size: 17px; color: var(--text); }
.path:hover:not(:disabled) { border-color: var(--accent); box-shadow: 0 4px 16px rgba(240, 160, 32, .18); }
.path.recommended { border-color: var(--accent); background: #fffaf0; }
.badge { justify-self: start; font-size: 11px; font-weight: 700; padding: 1px 8px; border-radius: 10px; background: var(--accent); color: var(--accent-ink); }
.foot { display: flex; justify-content: space-between; gap: 8px; margin-top: 16px; padding-top: 14px; border-top: 1px solid var(--line-soft); }
.lead { margin: 0 0 12px; color: var(--muted); }
.steps { margin: 0; padding-left: 22px; display: grid; gap: 12px; }
.steps li::marker { color: var(--accent); font-weight: 700; }
.steps strong { display: block; }
.inline-actions { display: flex; align-items: center; gap: 10px; margin-top: 8px; }
.hint { color: var(--muted); font-size: 12px; }
.warn { margin: 14px 0 0; padding: 10px 12px; border-radius: 6px; background: #fff7e6; border-left: 3px solid var(--accent); font-size: 13px; }
@media (max-width: 48rem) { .paths { grid-template-columns: minmax(0, 1fr); } }
</style>
