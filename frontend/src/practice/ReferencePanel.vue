<script setup lang="ts">
import type { CheckName, ReferenceMatch } from './api'
import { t } from '../i18n/locale'

const props = defineProps<{ matches: ReferenceMatch[]; names: CheckName[] }>()

function name(id: string): string {
  return props.names.find(item => item.id === id)?.label ?? id
}
</script>

<template>
  <section class="references" aria-labelledby="references-title">
    <h3 id="references-title">{{ t('参考答案对比', 'Compare with reference answers') }}</h3>
    <p class="help">{{ t('相似度只供参考，不影响判定。请对照原文自己判断哪里需要改。', 'Similarity is for reference only and does not affect the verdict. Compare the texts and decide what to change.') }}</p>
    <ul>
      <li v-for="match in matches" :key="match.id">
        <details>
          <summary>
            <strong>{{ name(match.id) }}</strong>
            <span class="similarity">{{ t(`相似度 ${match.similarity}%`, `${match.similarity}% similar`) }}</span>
            <meter min="0" max="100" :value="match.similarity" :aria-label="t('相似度', 'Similarity')"></meter>
          </summary>
          <pre>{{ match.output }}</pre>
        </details>
      </li>
    </ul>
  </section>
</template>

<style scoped>
.references ul { list-style: none; padding: 0; margin: 0; }
.references li { border-top: 1px solid var(--color-muted); padding: var(--space-2) 0; }
.references summary { display: flex; flex-wrap: wrap; align-items: center; gap: var(--space-2); cursor: pointer; }
.references meter { inline-size: 8rem; max-inline-size: 100%; }
.similarity { color: var(--color-muted-ink); }
</style>
