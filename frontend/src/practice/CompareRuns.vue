<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { readRun, type Run } from './api'
import { t } from '../i18n/locale'
import Dialog from '../ui/Dialog.vue'

const props = defineProps<{ ids: string[] }>()
defineEmits<{close:[]}>()
const rows = ref<Run[]>([])
const failed = ref(false)
onMounted(async () => {
  try {
    const data = await Promise.all(props.ids.map(readRun))
    rows.value = data.sort((a,b) => a.createdAt.localeCompare(b.createdAt))
  } catch { failed.value = true }
})
function change(id: string, status: string) {
  const before = rows.value[0]?.checks?.find(item => item.id === id)
  if (!before || before.status === status) return ''
  return status === 'PASS' ? t('新增通过','Now passing') : t('原先通过','Previously passed')
}
</script>
<template>
  <Dialog width="960px" @close="$emit('close')">
    <h2>{{ t('对比两次练习','Compare attempts') }}</h2>
    <p v-if="failed" role="alert">{{ t('记录无法读取。','Could not load attempts.') }}</p>
    <div class="comparison">
      <article v-for="(row,i) in rows" :key="row.runId">
        <h3>{{ new Date(row.createdAt).toLocaleString() }} · {{ row.score ?? '—' }} / 100</h3>
        <div v-for="(m,index) in row.messages" :key="index"><b>{{ m.role }}</b><pre>{{ m.content }}</pre></div>
        <b>{{ t('模型输出','Output') }}</b><pre>{{ row.rawOutput }}</pre>
        <p v-for="check in row.checks" :key="check.id">
          {{ check.status === 'PASS' ? '✓' : check.status === 'WARN' ? '!' : '✕' }} {{ check.id }}
          <b v-if="i">{{ change(check.id,check.status) }}</b>
        </p>
      </article>
    </div>
  </Dialog>
</template>
<style scoped>
.comparison { display:grid; grid-template-columns:repeat(auto-fit,minmax(min(100%, 20rem),1fr)); gap:1rem; }
article { min-width:0; overflow-wrap:anywhere; }
pre { white-space:pre-wrap; background:var(--bg); padding:.6rem; max-height:24vh; overflow:auto; }
</style>
