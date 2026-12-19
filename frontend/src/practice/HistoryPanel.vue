<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import CompareRuns from './CompareRuns.vue'
import { ApiError } from './api'
import { archiveRun, readArchive, readHistory, unarchive, type HistoryItem, type Page } from './account'
import { t } from '../model/copy'

const props = defineProps<{ problemId: string; revision: number; busy: boolean }>()
const emit = defineEmits<{ open: [runId: string] }>()

const pair = ref<HistoryItem[]>([])
const comparing = ref(false)
function selectable(item: HistoryItem) {
  const first = pair.value[0]
  return !first || pair.value.some(x=>x.runId===item.runId) ||
    (pair.value.length < 2 && item.version===first.version && item.caseId===first.caseId)
}
watch(() => props.problemId, () => { pair.value=[]; comparing.value=false })
const runs = ref<HistoryItem[]>([])
const runsNext = ref<string | null>(null)
const archived = ref<HistoryItem[]>([])
const archivedNext = ref<string | null>(null)
const error = ref('')
const loading = ref(false)

const statusLabel = (item: HistoryItem) => {
  if (item.verdict === 'PASSED') return `✓ ${t('通过', 'Passed')}`
  if (item.verdict) return `✕ ${t('未通过', 'Not passed')}`
  switch (item.status) {
    case 'PENDING': return t('未完成', 'Unfinished')
    case 'COMPLETED': return t('已完成', 'Completed')
    case 'FAILED': return `✕ ${t('执行失败', 'Request failed')}`
    case 'CANCELED': return t('已取消', 'Canceled')
    case 'EXPIRED': return t('已过期', 'Expired')
    default: return item.status
  }
}
const modeLabel = (mode: HistoryItem['mode']) => (mode === 'D0' ? t('手动', 'Manual') : t('直连', 'Direct'))
const archivedIds = computed(() => new Set(archived.value.map(item => item.runId)))

function merge(page: Page<HistoryItem>, target: HistoryItem[]) {
  const seen = new Set(target.map(item => item.runId))
  return [...target, ...page.items.filter(item => !seen.has(item.runId))]
}

async function reloadRuns() {
  const page = await readHistory(props.problemId)
  runs.value = page.items
  runsNext.value = page.nextCursor
}

async function reloadArchive() {
  const page = await readArchive()
  archived.value = page.items
  archivedNext.value = page.nextCursor
}

async function refresh() {
  loading.value = true
  error.value = ''
  try {
    await Promise.all([reloadRuns(), reloadArchive()])
  } catch (err) {
    error.value = err instanceof ApiError ? err.message : (err as Error).message
  } finally {
    loading.value = false
  }
}

async function more(kind: 'runs' | 'archive') {
  const cursor = kind === 'runs' ? runsNext.value : archivedNext.value
  if (!cursor) return
  try {
    const page = kind === 'runs'
      ? await readHistory(props.problemId, cursor)
      : await readArchive(cursor)
    if (kind === 'runs') {
      runs.value = merge(page, runs.value)
      runsNext.value = page.nextCursor
    } else {
      archived.value = merge(page, archived.value)
      archivedNext.value = page.nextCursor
    }
  } catch (err) {
    error.value = (err as Error).message
  }
}

async function toggle(item: HistoryItem) {
  error.value = ''
  try {
    if (item.submissionId) await unarchive(item.submissionId)
    else await archiveRun(item.runId)
    await refresh()
  } catch (err) {
    error.value = err instanceof ApiError ? err.message : (err as Error).message
  }
}

watch(() => [props.problemId, props.revision], refresh, { immediate: true })
</script>

<template>
  <section class="panel" aria-labelledby="history-heading">
    <div class="section-heading">
      <h2 id="history-heading">{{ t('运行历史', 'Run history') }}</h2>
      <button type="button" :disabled="loading || busy" @click="refresh">{{ t('刷新', 'Refresh') }}</button>
    </div>
    <p v-if="error" class="feedback error" role="alert">{{ error }}</p>
    <h3>{{ t('本题运行', 'Runs for this problem') }}</h3>
    <p v-if="!runs.length" class="help">{{ t('暂无运行记录。', 'No runs yet.') }}</p>
    <p v-if="runs.length" class="help">{{ t('勾选同版本、同用例的两次练习。','Pick two runs of the same version and case.') }}
      <button type="button" :disabled="pair.length!==2" @click="comparing=true">{{ t('对比','Compare') }} {{ pair.length }}/2</button>
    </p>
    <CompareRuns v-if="comparing" :ids="pair.map(item=>item.runId)" @close="comparing=false" />
    <ul class="runs">
      <li v-for="item in runs" :key="item.runId">
        <input v-if="item.status==='COMPLETED'" type="checkbox" v-model="pair" :value="item" :disabled="!selectable(item)"
          :aria-label="t('选择练习','Select run')+' '+item.createdAt" />
        <span class="meta">v{{ item.version }} · {{ item.caseId }} · {{ modeLabel(item.mode) }} · {{ statusLabel(item) }}</span>
        <span class="row-actions">
          <button type="button" :disabled="busy" @click="emit('open', item.runId)">{{ t('打开', 'Open') }}</button>
          <button v-if="item.submissionId || item.status === 'COMPLETED'" type="button" :disabled="busy" @click="toggle(item)">
            {{ item.submissionId ? t('取消归档', 'Unarchive') : t('归档', 'Archive') }}
          </button>
        </span>
      </li>
    </ul>
    <button v-if="runsNext" type="button" :disabled="loading" @click="more('runs')">{{ t('加载更多', 'Load more') }}</button>
    <h3>{{ t('已归档', 'Archived') }}</h3>
    <p v-if="!archived.length" class="help">{{ t('暂无归档。', 'Nothing archived.') }}</p>
    <ul class="runs">
      <li v-for="item in archived" :key="item.runId" :data-archived="archivedIds.has(item.runId)">
        <span class="meta">{{ item.problemId }} · v{{ item.version }} · {{ item.caseId }} · {{ modeLabel(item.mode) }} · {{ statusLabel(item) }}</span>
        <span class="row-actions">
          <button type="button" :disabled="busy" @click="emit('open', item.runId)">{{ t('打开', 'Open') }}</button>
          <button type="button" :disabled="busy" @click="toggle(item)">{{ t('取消归档', 'Unarchive') }}</button>
        </span>
      </li>
    </ul>
    <button v-if="archivedNext" type="button" :disabled="loading" @click="more('archive')">{{ t('加载更多', 'Load more') }}</button>
  </section>
</template>

<style scoped>
.runs { list-style: none; padding: 0; margin: 0 0 12px; }
.runs li { display: flex; justify-content: space-between; align-items: center; gap: 8px; border-top: 1px solid var(--line); padding: 8px 0; }
.row-actions { display: flex; gap: 8px; flex-shrink: 0; }
.feedback.error { color: var(--bad); background: var(--bad-bg); border-radius: 6px; padding: 8px 12px; }
</style>
