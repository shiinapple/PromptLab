<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { errorMessage } from '../practice/api'
import { readArchive, unarchive, type HistoryItem } from '../practice/account'

const items = ref<HistoryItem[]>([])
const next = ref<string | null>(null)
const loading = ref(true)
const error = ref('')

function label(i: HistoryItem) {
  if (i.verdict === 'PASSED') return '✓ 通过'
  if (i.verdict) return '✕ 未通过'
  return i.status
}

async function load(cursor?: string | null) {
  loading.value = true
  error.value = ''
  try {
    const page = await readArchive(cursor)
    items.value = cursor ? [...items.value, ...page.items] : page.items
    next.value = page.nextCursor
  } catch (err) {
    error.value = errorMessage(err)
  } finally {
    loading.value = false
  }
}

async function remove(i: HistoryItem) {
  if (!i.submissionId) return
  try {
    await unarchive(i.submissionId)
    items.value = items.value.filter(x => x.submissionId !== i.submissionId)
  } catch (err) {
    error.value = errorMessage(err)
  }
}

onMounted(() => load())
</script>

<template>
  <section class="page">
    <h1>已归档</h1>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-else-if="!loading && !items.length" class="muted">暂无归档。在题目的「提交记录」里可以归档通过的运行。</p>
    <table v-if="items.length" class="history wide">
      <tbody>
        <tr v-for="i in items" :key="i.runId">
          <td><a :href="`#/problem/${i.problemId}`">{{ i.problemId }} · v{{ i.version }}</a></td>
          <td>{{ i.caseId }} · {{ i.mode === 'DIRECT' ? '直连' : '手动' }}</td>
          <td class="h-verdict" :class="i.verdict === 'PASSED' ? 'ok' : 'bad'">{{ label(i) }}</td>
          <td class="muted h-time">{{ new Date(i.createdAt).toLocaleString('zh-CN', { hour12: false }) }}</td>
          <td class="h-action"><button class="text-btn" type="button" @click="remove(i)">取消归档</button></td>
        </tr>
      </tbody>
    </table>
    <div class="actions">
      <button v-if="next" class="btn" type="button" :disabled="loading" @click="load(next)">加载更多</button>
    </div>
  </section>
</template>
