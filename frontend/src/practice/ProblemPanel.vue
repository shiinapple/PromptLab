<script setup lang="ts">
import { computed, ref } from 'vue'
import type { Problem } from './api'
import { t } from '../i18n/locale'
import PublicCases from './PublicCases.vue'
import { useNarrow } from '../app/useNarrow'

const props = defineProps<{
  problem: Problem
  publicCase: Problem['cases'][number]
  historical: boolean
  loading: boolean
  /** 账号模式下才有练习记录标签。 */
  showHistory: boolean
}>()
defineEmits<{ current: []; selectCase: [id: string] }>()

// 左侧两个标签：题目描述（默认）与练习记录（由插槽提供内容）。
const tab = ref<'description' | 'history'>('description')

// 窄屏默认折叠题目说明，桌面端始终展开。
const narrow = useNarrow()
const expanded = ref(!narrow.value)

// 题目说明先按空行分段，再按句末标点拆成短句，每句单独成行，便于扫读；不改动题库内容本身。
const paragraphs = computed(() => props.problem.description
  .split(/\n\s*\n/)
  .flatMap(block => block.split(/(?<=[。！？])|(?<=[.!?])\s+/))
  .map(text => text.trim())
  .filter(Boolean))
</script>

<template>
  <aside class="panel problem">
    <div v-if="showHistory" class="tabs" role="group" :aria-label="t('题目与记录', 'Problem and history')">
      <button type="button" :aria-pressed="tab === 'description'" @click="tab = 'description'">
        {{ t('题目描述', 'Description') }}
      </button>
      <button type="button" :aria-pressed="tab === 'history'" @click="tab = 'history'">
        {{ t('练习记录', 'History') }}
      </button>
    </div>
    <div v-show="tab === 'description'">
      <h2>
        <button type="button" class="disclosure" aria-controls="problem-body" :aria-expanded="expanded || !narrow"
          :disabled="!narrow" @click="expanded = !expanded">
          {{ t('题目说明', 'Problem') }}
          <span v-if="narrow" aria-hidden="true">{{ expanded ? '▴' : '▾' }}</span>
        </button>
      </h2>
      <div id="problem-body" v-show="expanded || !narrow">
        <div class="description">
          <p v-for="(paragraph, index) in paragraphs" :key="index">{{ paragraph }}</p>
        </div>
        <p v-if="historical" class="help">
          {{ t('旧版本', 'Previous version') }}
          <button type="button" :disabled="loading" @click="$emit('current')">{{ t('切回当前版本', 'Switch to current version') }}</button>
        </p>
        <PublicCases :problem="problem" :public-case="publicCase" :loading="loading" @select-case="$emit('selectCase', $event)" />
      </div>
    </div>
    <div v-if="showHistory" v-show="tab === 'history'" class="history-tab">
      <slot name="history" />
    </div>
  </aside>
</template>

<style scoped>
.problem { min-height: 0; overflow: auto; }
.disclosure { all: unset; cursor: pointer; color: inherit; font: inherit; font-weight: 600; }
.disclosure:disabled { cursor: default; }
.disclosure:focus-visible { outline: 2px solid var(--accent); outline-offset: 2px; }
.tabs { display: flex; gap: 16px; margin: 0 0 12px; border-bottom: 1px solid var(--line); }
.tabs button { background: transparent; border: 0; border-radius: 0; padding: 8px 0; color: var(--muted); border-bottom: 2px solid transparent; margin-bottom: -1px; }
.tabs button[aria-pressed='true'] { color: var(--text); border-bottom-color: var(--accent); font-weight: 600; }
.tabs button:focus-visible { outline: 2px solid var(--accent); outline-offset: 2px; }
.history-tab :deep(.panel) { border: 0; box-shadow: none; padding: 0; }
.description p { margin: 0 0 8px; line-height: 1.75; }
@media (max-width: 48rem) {
  .problem { overflow: visible; }
}
</style>
