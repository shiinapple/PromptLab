<script setup lang="ts">
import type { Problem } from './api'
import { t } from '../i18n/locale'

defineProps<{ problem: Problem; publicCase: Problem['cases'][number]; loading: boolean }>()
defineEmits<{ selectCase: [id: string] }>()
</script>

<template>
  <p v-if="problem.i18n?.hint">{{ problem.i18n.hint }}</p>
  <details>
    <summary>{{ t('查看判题规则和权重', 'Rules and scoring') }}</summary>
    <p>{{ t('格式 20、完整性 30、约束 30、正确性 20。各维度按检查项权重计算通过率，再按适用维度的权重折算成百分制。格式错误为零分。全部必需项通过才过关。', 'Format 20, completeness 30, constraints 30, accuracy 20. Only applicable groups count. Pass all checks. Invalid format scores zero.') }}</p>
    <pre class="rule-json">{{ JSON.stringify({ schema: problem.schema, assertions: publicCase.assertions }, null, 2) }}</pre>
  </details>
  <h3>{{ t('公开用例', 'Public cases') }}</h3>
  <div v-if="problem.cases.length > 1" class="run-options" role="group" :aria-label="t('公开用例', 'Public cases')">
    <button v-for="(item, index) in problem.cases" :key="item.caseId" type="button" :disabled="loading"
      :aria-pressed="publicCase.caseId === item.caseId" @click="$emit('selectCase', item.caseId)">
      {{ t('用例', 'Case') }} {{ index + 1 }}
    </button>
  </div>
  <dl class="case-fields">
    <template v-for="(value, name) in publicCase.variables" :key="name">
      <dt>{{ name }}</dt>
      <dd class="case-text">{{ value }}</dd>
    </template>
  </dl>
  <dl class="facts meta">
    <div><dt>{{ t('题号', 'No.') }}</dt><dd>{{ problem.problemId }}</dd></div>
    <div><dt>{{ t('版本', 'Version') }}</dt><dd>v{{ problem.version }}</dd></div>
    <div><dt>{{ t('用例', 'Case') }}</dt><dd>{{ publicCase.caseId }}</dd></div>
  </dl>
</template>

<style scoped>
.rule-json { white-space: pre-wrap; overflow-wrap: anywhere; max-height: 35vh; overflow: auto; }
.case-fields { display: grid; grid-template-columns: minmax(0, 1fr); gap: 4px; margin: 0 0 12px; }
.case-fields dt { color: var(--muted); font-size: 12px; }
.case-fields dd { margin: 0 0 8px; }
.case-fields dd.case-text { margin-bottom: 0; }
.facts { display: flex; flex-wrap: wrap; gap: 8px 16px; margin: 16px 0 0; padding-top: 12px; border-top: 1px solid var(--line); }
.facts div { display: inline-flex; gap: 4px; }
.facts dt { color: var(--muted); }
.facts dd { margin: 0; color: var(--text); font-variant-numeric: tabular-nums; }
</style>
