<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { readProblems, errorMessage, type ProblemSummary } from '../practice/api'
import { readArchive } from '../practice/account'
import { categoryLabel, difficultyLabel } from '../practice/labels'
import { session } from '../lib/session'

const items = ref<ProblemSummary[]>([])
const solved = ref<Set<string>>(new Set())
const error = ref('')
const loading = ref(true)
const keyword = ref('')
const difficulty = ref('')
const category = ref('')

const categories = computed(() => [...new Set(items.value.map(p => p.category))])
const difficulties = computed(() => [...new Set(items.value.map(p => p.difficulty))])

const rows = computed(() => items.value.filter(p => {
  const matchText = !keyword.value || p.title.includes(keyword.value) || p.problemId.includes(keyword.value)
  const matchDiff = !difficulty.value || p.difficulty === difficulty.value
  const matchCat = !category.value || p.category === category.value
  return matchText && matchDiff && matchCat
}))

function openProblem(id: string) {
  location.hash = `#/problem/${id}`
}

onMounted(async () => {
  try {
    items.value = (await readProblems('zh-CN')).items
    // 状态列：查看本人已归档的提交（只读前 5 页，超出部分暂不统计）。
    if (session.state === 'user') {
      let cursor: string | null | undefined
      for (let page = 0; page < 5; page++) {
        const result = await readArchive(cursor)
        result.items.filter(i => i.verdict === 'PASSED').forEach(i => solved.value.add(i.problemId))
        if (!result.nextCursor) break
        cursor = result.nextCursor
      }
    }
  } catch (err) {
    error.value = errorMessage(err)
  } finally {
    loading.value = false
  }
})
</script>

<template>
  <section class="list-page">
    <div class="list-head">
      <h1>题库</h1>
      <div class="filters">
        <input v-model="keyword" class="search" placeholder="搜索题号或标题" />
        <select v-model="difficulty" aria-label="难度">
          <option value="">全部难度</option>
          <option v-for="d in difficulties" :key="d" :value="d">{{ difficultyLabel(d) }}</option>
        </select>
      </div>
    </div>
    <div class="cat-chips" role="group" aria-label="按类别筛选">
      <button type="button" :class="{ on: !category }" @click="category = ''">全部</button>
      <button
        v-for="c in categories"
        :key="c"
        type="button"
        :class="{ on: category === c }"
        :aria-pressed="category === c"
        @click="category = c"
      >{{ categoryLabel(c) }}</button>
    </div>

    <p v-if="error" class="error" role="alert">题库加载失败：{{ error }}</p>
    <p v-else-if="loading" class="muted">加载中…</p>

    <table v-else class="problem-table">
      <thead>
        <tr>
          <th class="col-status">状态</th>
          <th class="col-id">#</th>
          <th>标题</th>
          <th class="col-cat">类别</th>
          <th class="col-diff">难度</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="p in rows" :key="p.problemId" @click="openProblem(p.problemId)">
          <td class="col-status"><span v-if="solved.has(p.problemId)" class="solved" title="已通过">✓</span></td>
          <td class="col-id">{{ p.problemId }}</td>
          <td class="col-title">{{ p.title }}</td>
          <td class="col-cat">{{ categoryLabel(p.category) }}</td>
          <td class="col-diff"><span class="diff" :class="p.difficulty">{{ difficultyLabel(p.difficulty) }}</span></td>
        </tr>
        <tr v-if="!rows.length">
          <td colspan="5" class="empty">没有匹配的题目</td>
        </tr>
      </tbody>
    </table>
  </section>
</template>
