<script setup lang="ts">
// 渲染隐私政策或服务条款。文本在 legal.ts，这里只负责排版。
import { computed } from 'vue'
import { t } from '../i18n/locale'
import { LEGAL_DOCUMENTS, LEGAL_EFFECTIVE_DATE, type LegalKind } from './legal'

const props = defineProps<{ kind: LegalKind }>()
const doc = computed(() => LEGAL_DOCUMENTS[props.kind])
</script>

<template>
  <article class="panel legal">
    <h1>{{ t(...doc.title) }}</h1>
    <p class="meta">{{ t('生效日期', 'Effective') }} {{ LEGAL_EFFECTIVE_DATE }}</p>
    <section v-for="section in doc.sections" :key="section.heading[1]">
      <h2>{{ t(...section.heading) }}</h2>
      <p v-for="paragraph in section.paragraphs" :key="paragraph[1]">{{ t(...paragraph) }}</p>
    </section>
    <a href="#">{{ t('返回练习', 'Back to practice') }}</a>
  </article>
</template>

<style scoped>
.legal { max-width: 46rem; }
.legal h2 { margin-top: var(--space-5); }
</style>
