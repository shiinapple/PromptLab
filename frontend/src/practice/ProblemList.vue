<script setup lang="ts">
import { computed, ref } from 'vue'
import type { ProblemProgress, ProblemSummary } from './api'
import { t } from '../i18n/locale'

const props = defineProps<{ problems: ProblemSummary[]; progress: ProblemProgress[]; current?: string; loading: boolean }>()
defineEmits<{ select: [id: string] }>()

const category = ref('')
const difficulty = ref('')

// 题库可以加新的分类或难度，没有译名时直接显示原值。
const categoryNames: Record<string, () => string> = {
  fundamentals: () => t('基础', 'Fundamentals'),
  development: () => t('开发', 'Development'),
  business: () => t('业务', 'Business'),
  roleplay: () => t('角色扮演', 'Role play'),
  security: () => t('安全', 'Security'),
}
const difficultyNames: Record<string, () => string> = {
  beginner: () => t('入门', 'Beginner'),
  basic: () => t('基础', 'Basic'),
  intermediate: () => t('进阶', 'Intermediate'),
  advanced: () => t('高级', 'Advanced'),
}

function categoryName(value: string) { return categoryNames[value]?.() ?? value }
function difficultyName(value: string) { return difficultyNames[value]?.() ?? value }

const categories = computed(() => [...new Set(props.problems.map(item => item.category))])
const difficulties = computed(() => [...new Set(props.problems.map(item => item.difficulty))])
const visible = computed(() => props.problems.filter(item =>
  (!category.value || item.category === category.value) && (!difficulty.value || item.difficulty === difficulty.value)))

function progressOf(id: string) {
  return props.progress.find(item => item.problemId === id)
}
</script>

<template>
  <nav class="problem-list" :aria-label="t('题目列表', 'Problems')">
    <div class="filters">
      <label>
        {{ t('分类', 'Category') }}
        <select v-model="category">
          <option value="">{{ t('全部', 'All') }}</option>
          <option v-for="value in categories" :key="value" :value="value">{{ categoryName(value) }}</option>
        </select>
      </label>
      <label>
        {{ t('难度', 'Difficulty') }}
        <select v-model="difficulty">
          <option value="">{{ t('全部', 'All') }}</option>
          <option v-for="value in difficulties" :key="value" :value="value">{{ difficultyName(value) }}</option>
        </select>
      </label>
    </div>
    <ul>
      <li v-for="item in visible" :key="item.problemId" :class="{ current: current === item.problemId }">
        <button type="button" :disabled="loading" :aria-pressed="current === item.problemId"
          :aria-describedby="`problem-meta-${item.problemId}`" @click="$emit('select', item.problemId)">{{ item.problemId }} · {{ item.title }}</button>
        <span :id="`problem-meta-${item.problemId}`" class="meta">
          {{ categoryName(item.category) }} · {{ difficultyName(item.difficulty) }}<template v-if="progressOf(item.problemId)">
            · <span class="progress" :class="{ done: progressOf(item.problemId)!.casesPassed === progressOf(item.problemId)!.casesTotal }">{{
              progressOf(item.problemId)!.casesPassed === progressOf(item.problemId)!.casesTotal ? '✓ ' : '' }}{{
              t(`用例通过 ${progressOf(item.problemId)!.casesPassed}/${progressOf(item.problemId)!.casesTotal}`,
                `${progressOf(item.problemId)!.casesPassed}/${progressOf(item.problemId)!.casesTotal} cases passed`) }}</span>
          </template>
        </span>
      </li>
    </ul>
    <p v-if="!visible.length" class="help">{{ t('没有符合条件的题目。', 'No problems match these filters.') }}</p>
  </nav>
</template>

<style scoped>
.problem-list { margin-bottom: var(--space-5); }
.filters { display: flex; flex-wrap: wrap; gap: var(--space-3); margin-bottom: var(--space-3); }
.filters label { display: flex; align-items: center; gap: var(--space-2); }
ul { list-style: none; padding: 0; margin: 0; display: grid; grid-template-columns: repeat(auto-fill, minmax(14rem, 1fr)); gap: var(--space-2); }
li { display: grid; gap: var(--space-1); padding: var(--space-2); border: 1px solid var(--color-muted); border-radius: var(--radius-list); }
li.current { border-color: var(--color-primary); }
li button { inline-size: 100%; text-align: start; font-weight: var(--font-weight-medium); }
.meta, .progress { color: var(--color-muted-ink); font-size: var(--font-size-label); }
.progress.done { color: var(--color-success-text); }
</style>
<style scoped>
li button[aria-pressed='true'] { box-shadow: var(--shadow-card); }
</style>
