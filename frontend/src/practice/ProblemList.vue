<script setup lang="ts">
import { computed, ref } from 'vue'
import type { ProblemSummary } from './api'
import { t } from '../i18n/locale'
import { categoryLabel, difficultyLabel } from './labels'

const props = defineProps<{ problems: ProblemSummary[]; loading: boolean }>()
defineEmits<{ open: [id: string] }>()

const query = ref('')
const category = ref('')
const difficulty = ref('')

// 筛选项由题库数据生成，新增题目时无需改组件。
const categories = computed(() => [...new Set(props.problems.map(item => item.category))])
const difficulties = computed(() => [...new Set(props.problems.map(item => item.difficulty))])

const visible = computed(() => {
  const keyword = query.value.trim().toLowerCase()
  return props.problems.filter(item =>
    (!category.value || item.category === category.value)
    && (!difficulty.value || item.difficulty === difficulty.value)
    && (!keyword || item.title.toLowerCase().includes(keyword) || item.problemId.includes(keyword)))
})
</script>

<template>
  <section class="catalog" :aria-label="t('题库', 'Problems')">
    <div class="filters" role="search">
      <label class="search">
        <span class="visually-hidden">{{ t('搜索题目', 'Search problems') }}</span>
        <input v-model="query" type="search" :placeholder="t('搜索题号或题目名称', 'Search by number or title')">
      </label>
      <label>
        {{ t('分类', 'Category') }}
        <select v-model="category">
          <option value="">{{ t('全部', 'All') }}</option>
          <option v-for="item in categories" :key="item" :value="item">{{ categoryLabel(item) }}</option>
        </select>
      </label>
      <label>
        {{ t('难度', 'Difficulty') }}
        <select v-model="difficulty">
          <option value="">{{ t('全部', 'All') }}</option>
          <option v-for="item in difficulties" :key="item" :value="item">{{ difficultyLabel(item) }}</option>
        </select>
      </label>
    </div>

    <p v-if="loading" class="empty" role="status">{{ t('正在加载题目…', 'Loading problems…') }}</p>
    <p v-else-if="!problems.length" class="empty">{{ t('暂无题目。', 'No problems yet.') }}</p>
    <p v-else-if="!visible.length" class="empty">{{ t('没有符合条件的题目。', 'No matching problems.') }}</p>
    <table v-else class="problem-table">
      <thead>
        <tr>
          <th scope="col" class="col-number">{{ t('题号', 'No.') }}</th>
          <th scope="col">{{ t('题目名称', 'Title') }}</th>
          <th scope="col" class="col-category">{{ t('分类', 'Category') }}</th>
          <th scope="col">{{ t('难度', 'Difficulty') }}</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="item in visible" :key="item.problemId">
          <td class="col-number num">{{ item.problemId }}</td>
          <td><button type="button" class="title-link" @click="$emit('open', item.problemId)">{{ item.title }}</button></td>
          <td class="col-category">{{ categoryLabel(item.category) }}</td>
          <td><span class="difficulty">{{ difficultyLabel(item.difficulty) }}</span></td>
        </tr>
      </tbody>
    </table>
  </section>
</template>

<style scoped>
.catalog { background: var(--panel); border: 1px solid var(--line); border-radius: 8px; box-shadow: 0 1px 2px rgba(28,31,36,.04); overflow: hidden; }
.filters { display: flex; flex-wrap: wrap; align-items: center; gap: 12px; padding: 16px; border-bottom: 1px solid var(--line); font-size: 12px; color: var(--muted); }
.filters label { display: inline-flex; align-items: center; gap: 8px; }
.search { flex: 1 1 14rem; }
.search input { width: 100%; }
input, select { font: inherit; color: inherit; padding: 8px 12px; border: 1px solid var(--line); border-radius: 6px; background: var(--panel); }
input:focus-visible, select:focus-visible, .title-link:focus-visible { outline: 2px solid var(--accent); outline-offset: 2px; }
.visually-hidden { position: absolute; width: 1px; height: 1px; overflow: hidden; clip: rect(0 0 0 0); white-space: nowrap; }
.empty { margin: 0; padding: 24px 16px; text-align: center; color: var(--muted); }
.problem-table { width: 100%; border-collapse: collapse; font-size: 14px; }
.problem-table th { text-align: left; font-size: 12px; font-weight: 600; color: var(--muted); padding: 8px 16px; border-bottom: 1px solid var(--line); }
.problem-table td { padding: 12px 16px; border-bottom: 1px solid var(--line); vertical-align: middle; }
.problem-table tbody tr:last-child td { border-bottom: 0; }
.problem-table tbody tr:hover { background: var(--bg); }
.col-number { width: 5rem; }
.col-category { width: 12rem; }
.num { color: var(--muted); font-variant-numeric: tabular-nums; }
.title-link { all: unset; cursor: pointer; color: var(--text); font-weight: 600; }
.title-link:hover { color: var(--accent); }
.difficulty { display: inline-block; padding: 4px 8px; border-radius: 999px; background: var(--bg); color: var(--text); font-size: 12px; }
@media (max-width: 48rem) {
  .col-category { display: none; }
  .problem-table th, .problem-table td { padding: 12px; }
}
</style>
