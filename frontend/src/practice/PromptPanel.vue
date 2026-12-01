<script setup lang="ts">
import type { RunMode } from './api'
import type { Message } from './messages'
import type { ConnectionProfile } from '../model/connection'
import { computed } from 'vue'
import { validModel } from '../model/connection'
import { t } from '../model/copy'
import type { EditorPrefs } from './settings'
import { effectivePrefs } from './settings'

const props = defineProps<{
  editorPrefs?: EditorPrefs
  preview: { messages?: Message[]; error?: string }
  /** 编辑槽所在消息的角色。 */
  role: string | undefined
  mode: RunMode
  connection: ConnectionProfile | undefined
  busy: boolean
  historical: boolean
  settingsOpen: boolean
  /** 当前题目的公开用例数；多于一个时可以一次运行全部。 */
  caseCount?: number
  hasRun: boolean
  /** 当前页面没有可练习的题目：文字框保留但只读，运行按钮禁用。 */
  idle?: boolean
}>()
defineEmits<{ restore: []; run: []; runAll: []; configure: []; 'update:mode': [value: RunMode] }>()
const prompt = defineModel<string>({ required: true })
function onInput(event: Event) {
  prompt.value = (event.target as HTMLTextAreaElement).value
}
// 题包只定义一个可编辑槽：role 决定它是 System 还是 User 消息，不提供切换。
const isSystem = computed(() => props.role === 'system')
const roleBadge = computed(() => (props.role === 'system' ? 'SYSTEM' : props.role === 'user' ? 'USER' : ''))
const roleTip = computed(() => isSystem.value
  ? t('这一题只改 System 消息：它是发给模型的第一条消息，用来设定角色和规则。用户的题目输入作为 user 消息接在它后面。',
    'This exercise edits only the System message: the first message sent to the model, which sets the role and rules. The user input follows as a user message.')
  : t('这一题只改 User 消息：它是发给模型的用户指令，可以引用题目变量（如 {{requirement}}）。',
    'This exercise edits only the User message: the instruction sent as the user turn. It may reference exercise variables such as {{requirement}}.'))
const promptStyle = computed(() => {
  const prefs = effectivePrefs(props.editorPrefs ?? {})
  return { fontSize: `${prefs.fontSize}px`, tabSize: prefs.tabSize, whiteSpace: prefs.wordWrap ? 'pre-wrap' : 'pre' }
})
</script>

<template>
  <section class="panel editor" :class="{ 'is-system': isSystem && !idle }">
    <h2 class="editor-head">
      <label for="prompt">{{ isSystem ? t('系统提示词', 'System Prompt') : t('提示词', 'Prompt') }}</label>
      <span v-if="roleBadge && !idle" class="role-badge">{{ roleBadge }}</span>
      <span v-if="roleBadge && !idle" class="role-help">
        <span class="role-hint" tabindex="0" aria-describedby="role-tip" aria-label="?">?</span>
        <span id="role-tip" role="tooltip" class="role-tip">{{ roleTip }}</span>
      </span>
    </h2>
    <textarea id="prompt" :value="idle ? '' : prompt" rows="6" spellcheck="false" :style="promptStyle"
      :disabled="idle" :placeholder="idle ? t('这一课没有练习。想练习，请到第 1 课或题库。', 'This lesson has no exercise. Try lesson 1 or the problem list.') : undefined"
      :aria-describedby="preview.error ? 'prompt-error' : undefined" :aria-invalid="Boolean(preview.error)"
      @input="onInput" />
    <p v-if="preview.error" id="prompt-error" class="field-error" role="alert">{{ preview.error }}</p>
    <details>
      <summary>{{ t('请求预览', 'Request preview') }}</summary>
      <pre id="preview">{{ preview.messages ? JSON.stringify(preview.messages, null, 2) : t('请先修正 Prompt。', 'Fix the prompt first.') }}</pre>
    </details>
    <div class="run-options" role="group" :aria-label="t('运行方式', 'Run mode')">
      <button type="button" :aria-pressed="mode === 'DIRECT'" :disabled="busy" @click="$emit('update:mode', 'DIRECT')">
        {{ t('浏览器直连', 'Direct connection') }}
      </button>
      <button type="button" :aria-pressed="mode === 'D0'" :disabled="busy" @click="$emit('update:mode', 'D0')">
        {{ t('手动运行', 'Manual run') }}
      </button>
    </div>
    <p v-if="mode === 'DIRECT'" class="help">
      <template v-if="connection && validModel(connection.model)">
        {{ connection.name || connection.model }} · {{ connection.stream ? t('流式输出', 'Streaming') : t('普通响应', 'JSON response') }}
      </template>
      <button v-else type="button" :disabled="busy" @click="$emit('configure')">{{ t('配置模型', 'Configure model') }}</button>
    </p>
    <div class="actions">
      <button type="button" :disabled="idle" @click="$emit('restore')">{{ t('恢复模板', 'Restore template') }}</button>
      <button class="primary" type="button"
        :disabled="idle || historical || !!preview.error || busy || (mode === 'DIRECT' && (settingsOpen || !connection || !validModel(connection.model)))"
        @click="$emit('run')">
        {{ mode === 'DIRECT' ? t('运行并判题', 'Run and grade')
          : hasRun ? t('新建运行', 'New run') : t('创建运行', 'Create run') }}
      </button>
      <button v-if="mode === 'DIRECT' && (caseCount ?? 0) > 1" id="run-all" type="button"
        :disabled="idle || historical || !!preview.error || busy || settingsOpen || !connection || !validModel(connection.model)"
        :title="t(`依次调用模型 ${caseCount} 次`, `Calls the model ${caseCount} times`)" @click="$emit('runAll')">
        {{ t(`运行全部 ${caseCount} 个用例`, `Run all ${caseCount} cases`) }}
      </button>
      <button v-if="mode === 'D0' && (caseCount ?? 0) > 0" id="manual-all" type="button"
        :disabled="idle || historical || !!preview.error || busy"
        :title="t('为每个用例生成运行，并给出一条终端命令', 'Create a run for every case and get one terminal command')" @click="$emit('runAll')">
        {{ t('终端运行全部用例', 'Run all cases in terminal') }}
      </button>
    </div>
  </section>
</template>
