<script setup lang="ts">
import { computed } from 'vue'
import { guideHtml, lesson1Extra, type Lesson } from './lessons'

const props = defineProps<{ lesson: Lesson; done: boolean }>()

// 题目描述样式：标题 → 标签 → 描述 → 示例 → 判题提示 → 真实用处。内容全部来自 course/lessons.ts 的静态文本。
const escapeText = (value: string) => value.replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;')
const body = computed(() => {
  const l = props.lesson
  if (l.guide) return guideHtml
  const ex = l.n === 1 ? lesson1Extra : undefined
  const section = (title: string, html: string) => `<h3>${title}</h3>${html}`
  return [
    `<h1>${l.graduation ? l.title : `第 ${l.n} 课 · ${l.title}`}</h1>`,
    `<div class="tag-row"><span class="tag">${l.group}</span>${l.graduation ? '' : `<span class="tag">第 ${l.n} 课</span>`}${props.done ? '<span class="tag tag-done">已完成</span>' : ''}</div>`,
    ex ? `<div class="why">${ex.why}</div>` : '',
    section('题目描述', `<p>${escapeText(l.scene)}</p><p>${escapeText(l.task)}</p>`),
    ex ? section('示例', `<div class="example"><p><span class="ex-label">差的写法</span><code>${ex.bad}</code></p><p><span class="ex-label good">好的写法</span><code>${ex.good}</code></p><p class="ex-note">${ex.check}</p></div>`) : '',
    section('判题规则', `<ul><li>${escapeText(l.judge)}</li></ul>`),
    section('真实用处', `<p>${escapeText(l.use)}</p>`),
  ].join('')
})
</script>

<template>
  <!-- 内容全部来自 course/lessons.ts 的静态文本，不含用户输入。 -->
  <div class="lesson-body" v-html="body" />
</template>
