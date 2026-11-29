<script setup lang="ts">
import { computed } from 'vue'
import type { Batch, BatchItem } from './batch'
import { summarize } from './batch'
import { statusTitle } from './labels'
import { t } from '../i18n/locale'

const props = defineProps<{ batch: Batch; focusedRunId?: string }>()
defineEmits<{ focus: [caseId: string] }>()

const summary = computed(() => summarize(props.batch))

function stateText(item: BatchItem): string {
  if (item.run && item.run.verdict) return statusTitle(item.run.verdict)
  if (item.run && item.run.status !== 'PENDING') return statusTitle(item.run.status)
  switch (item.state) {
    case 'running': return t('等待中', 'Waiting')
    case 'unsaved': return t('结果未保存', 'Result not saved')
    case 'skipped': return t('已跳过', 'Skipped')
    case 'done': return t('已结束', 'Finished')
    default: return t('未开始', 'Not started')
  }
}

function tone(item: BatchItem): 'passed' | 'failed' | 'open' {
  if (item.run?.verdict === 'PASSED') return 'passed'
  if (item.run?.verdict) return 'failed'
  return 'open'
}
</script>

<template>
  <section class="batch" :aria-label="t('全部用例结果', 'All case results')">
    <p class="summary" role="status" aria-live="polite">
      {{ t('通过', 'Passed') }} {{ summary.passed }} / {{ summary.total }}
      · {{ t('未通过', 'Failed') }} {{ summary.failed }}
      · {{ t('未完成', 'Unfinished') }} {{ summary.open }}
    </p>
    <ol class="cases">
      <li v-for="(item, index) in batch.items" :key="item.caseId">
        <button type="button" class="case" :data-tone="tone(item)" :disabled="!item.run"
          :aria-pressed="!!item.runId && item.runId === focusedRunId" @click="$emit('focus', item.caseId)">
          <span class="case-id">{{ t('用例', 'Case') }} {{ index + 1 }} · {{ item.caseId }}</span>
          <span class="case-state">{{ stateText(item) }}</span>
        </button>
      </li>
    </ol>
  </section>
</template>

<style scoped>
.batch { margin: 0 0 12px; }
.summary { margin: 0 0 8px; font-size: 12px; color: var(--muted); }
.cases { list-style: none; margin: 0; padding: 0; display: grid; gap: 4px; }
.case { width: 100%; display: flex; justify-content: space-between; gap: 8px; text-align: left; }
.case[data-tone='passed'] .case-state { color: var(--text); font-weight: 600; }
.case[data-tone='failed'] .case-state { color: var(--bad); }
.case[aria-pressed='true'] { box-shadow: 0 1px 2px rgba(28,31,36,.04); }
.case-id, .case-state { font-size: 12px; }
</style>
