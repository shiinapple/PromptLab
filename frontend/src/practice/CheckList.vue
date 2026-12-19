<script setup lang="ts">
import type { Check, CheckName } from './api'
import { checkLabel, describeFailure } from './labels'
import { t } from '../i18n/locale'

const dimensions = { format: ['格式','Format'], content: ['完整性','Completeness'], constraints: ['约束','Constraints'], accuracy: ['正确性','Accuracy'] } as const
defineProps<{ checks: Check[]; names?: CheckName[] }>()
</script>

<template>
  <ul class="checks">
    <li v-for="check in checks" :key="check.id" :class="{ 'field-error': check.status === 'FAIL', warning: check.status === 'WARN' }">
      <small v-if="check.dimension && dimensions[check.dimension]">{{ t(dimensions[check.dimension][0],dimensions[check.dimension][1]) }} · </small>
      <strong>{{ checkLabel(check, names) }}</strong>
      <span>
        <span aria-hidden="true">{{ check.status === 'PASS' ? '✓' : check.status === 'WARN' ? '!' : '✕' }}</span>
        {{ check.status === 'PASS' ? t('通过', 'Passed') : describeFailure(check) }}
      </span>
    </li>
  </ul>
</template>
