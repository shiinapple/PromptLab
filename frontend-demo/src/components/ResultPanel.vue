<script setup lang="ts">
import { ref } from 'vue'
import type { Run } from '../practice/api'
import { checkLabel, describeFailure, statusTitle } from '../practice/labels'

defineProps<{ run: Run | undefined; running: boolean; streamText: string }>()
const open = ref(false)
</script>

<template>
  <div class="result">
    <div v-if="running" class="state">
      <span class="spinner" /> 正在请求模型…
      <pre v-if="streamText" class="stream">{{ streamText }}</pre>
    </div>

    <div v-else-if="!run" class="state muted">运行会在浏览器中请求模型，再由后端判题。</div>

    <template v-else>
      <div class="verdict" :class="run.verdict === 'PASSED' ? 'ok' : (run.verdict ? 'bad' : 'muted')">
        <strong>{{ statusTitle(run.verdict ?? run.status) }}</strong>
        <span class="muted">{{ run.caseId }} · {{ run.mode === 'DIRECT' ? '直连' : '手动' }}</span>
        <span v-if="run.failureCode" class="muted">失败原因：{{ run.failureCode }}</span>
      </div>

      <ul v-if="run.checks" class="checks">
        <li v-for="c in run.checks" :key="c.id" :class="c.status === 'PASS' ? 'ok' : 'bad'">
          <span class="mark">{{ c.status === 'PASS' ? '✓' : '✗' }}</span>
          <span>{{ checkLabel(c) }}<em v-if="c.status !== 'PASS'"> — {{ describeFailure(c) }}</em></span>
        </li>
      </ul>

      <div v-if="run.rawOutput != null" class="raw-block">
        <button class="text-btn" type="button" @click="open = !open">{{ open ? '收起模型输出' : '查看模型输出' }}</button>
        <pre v-if="open">{{ run.rawOutput }}</pre>
      </div>
    </template>
  </div>
</template>
