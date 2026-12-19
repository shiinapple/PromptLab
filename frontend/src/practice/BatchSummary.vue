<script setup lang="ts">
import { batchScore } from '../judge/judge.ts'
import { computed } from 'vue'
import type { BatchItem } from './usePractice'
import { statusTitle } from './labels'
import { t } from '../i18n/locale'

const props = defineProps<{ items: BatchItem[]; running: boolean; retryable?: boolean }>()
defineEmits<{ open: [runId: string]; stop: []; retry: [] }>()

const average = computed(() => batchScore(props.items))
const passed = computed(() => props.items.filter(item => item.verdict === 'PASSED').length)
const finished = computed(() => props.items.filter(item => item.state === 'done' || item.state === 'failed').length)

function stateText(item: BatchItem): string {
  switch (item.state) {
    case 'waiting': return t('等待中', 'Waiting')
    case 'running': return t('运行中…', 'Running…')
    case 'pending': return t('等待导入', 'Awaiting import')
    case 'skipped': return t('未运行', 'Not run')
    case 'failed': return t('执行失败', 'Request failed')
    default: return statusTitle(item.verdict ?? 'COMPLETED')
  }
}
</script>

<template>
  <section class="panel" aria-labelledby="batch-heading">
    <div class="section-heading">
      <h2 id="batch-heading">{{ t('全部用例结果', 'All cases') }}</h2>
      <button v-if="retryable" type="button" @click="$emit('retry')">{{ t('只重试未完成用例','Retry unfinished cases') }}</button>
      <button v-if="running" type="button" @click="$emit('stop')">{{ t('停止', 'Stop') }}</button>
    </div>
    <p id="batch-summary" role="status">
      {{ t(`已完成 ${finished}/${items.length}，通过 ${passed} 个。`, `${finished}/${items.length} finished, ${passed} passed.`) }}
    </p>
    <div id="batch-average">
      <strong v-if="average !== null"> · {{ t('平均分', 'Average') }} {{ average }}/100</strong>
      <span v-else> · {{ t('全部用例完成后计算平均分', 'Average available after all cases finish') }}</span>
    </div>
    <table>
      <thead>
        <tr><th scope="col">{{ t('用例', 'Case') }}</th><th scope="col">{{ t('结果', 'Result') }}</th><th scope="col">{{ t('得分', 'Score') }}</th><th scope="col"></th></tr>
      </thead>
      <tbody>
        <tr v-for="(item, index) in items" :key="item.caseId" :class="{ 'field-error': item.state === 'failed' || item.verdict && item.verdict !== 'PASSED' }">
          <td>{{ t('用例', 'Case') }} {{ index + 1 }}</td>
          <td>{{ item.verdict === 'PASSED' ? '✓ ' : '' }}{{ stateText(item) }}</td>
          <td>{{ typeof item.score === 'number' ? item.score : '—' }}</td>
          <td><button v-if="item.runId && !running" type="button" @click="$emit('open', item.runId)">{{ t('查看', 'View') }}</button></td>
        </tr>
      </tbody>
    </table>
  </section>
</template>

<style scoped>
table { inline-size: 100%; border-collapse: collapse; }
th, td { text-align: start; padding: var(--space-2) var(--space-1); border-top: 1px solid var(--color-muted); }
th { color: var(--color-muted-ink); font-weight: var(--font-weight-medium); }
</style>
