<script setup lang="ts">
import { computed, ref } from 'vue'
import type { ProblemProgress } from '../practice/api'
import { t } from '../i18n/locale'
import CourseLesson from './CourseLesson.vue'
import { lessons } from './lessons'

// 新手课程：折叠列表 + 当前课的讲解。每课连接一个练习题，点击后切到该题。
const props = defineProps<{ current?: string; progress: ProblemProgress[] }>()
const emit = defineEmits<{ select: [problemId: string] }>()

const open = ref(false)
const guideShown = ref(false)

/** 某题是否所有用例都已通过。 */
function passed(problemId: string | null): boolean {
  const entry = props.progress.find(item => item.problemId === problemId)
  return !!entry && entry.casesPassed === entry.casesTotal
}

// 当前题对应的课；第 0 课（使用说明）没有题，由 guideShown 控制。
const active = computed(() => guideShown.value
  ? lessons[0]
  : lessons.find(lesson => lesson.problem !== null && lesson.problem === props.current))

function pick(n: number) {
  const lesson = lessons[n]
  guideShown.value = lesson.guide === true
  if (lesson.problem) emit('select', lesson.problem)
}
</script>

<template>
  <section class="panel course" aria-labelledby="course-heading">
    <h2 id="course-heading">
      <button type="button" class="toggle" :aria-expanded="open" aria-controls="course-list" @click="open = !open">
        {{ t('新手课程', 'Course') }} <span aria-hidden="true">{{ open ? '▴' : '▾' }}</span>
      </button>
    </h2>
    <ol v-show="open" id="course-list" class="lessons">
      <li v-for="lesson in lessons" :key="lesson.n">
        <button type="button" :aria-current="active?.n === lesson.n" @click="pick(lesson.n)">
          <span v-if="lesson.problem" class="mark" aria-hidden="true">{{ passed(lesson.problem) ? '✓' : '○' }}</span>
          {{ lesson.guide ? '' : `${lesson.n}. ` }}{{ lesson.title }}
        </button>
      </li>
    </ol>
    <CourseLesson v-if="active" :lesson="active" :done="passed(active.problem)" />
  </section>
</template>

<style scoped>
.toggle { all: unset; cursor: pointer; font-weight: 600; }
.toggle:focus-visible { outline: 2px solid var(--color-primary); outline-offset: 2px; }
.lessons { list-style: none; margin: 8px 0; padding: 0; display: grid; gap: 2px; }
.lessons button { all: unset; cursor: pointer; padding: 4px 8px; border-radius: 6px; display: block; width: calc(100% - 16px); }
.lessons button[aria-current='true'] { background: var(--color-secondary); font-weight: 600; }
.lessons button:focus-visible { outline: 2px solid var(--color-primary); outline-offset: 2px; }
.mark { display: inline-block; width: 1.2em; color: var(--color-success-text); }
.course :deep(.lesson-body h1) { font-size: 1.25rem; margin: 12px 0 8px; }
.course :deep(.lesson-body h3) { font-size: 1rem; margin: 16px 0 6px; }
.course :deep(.tag-row) { display: flex; flex-wrap: wrap; gap: 6px; margin-bottom: 12px; }
.course :deep(.tag) { font-size: .8rem; background: var(--color-secondary); border-radius: 4px; padding: 2px 8px; }
.course :deep(.tag-done) { background: var(--color-success-surface); color: var(--color-success-text); }
.course :deep(.why), .course :deep(.example) { background: var(--color-secondary); border-radius: 6px; padding: 10px 12px; margin: 6px 0; }
.course :deep(code) { background: var(--color-muted); border-radius: 4px; padding: 1px 5px; }
</style>
