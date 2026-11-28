<script setup lang="ts">
import { ref } from 'vue'
import { ApiError } from './api'
import { deleteAccount } from './account'
import { t } from '../model/copy'

const emit = defineEmits<{ deleted: [] }>()

const busy = ref(false)
const confirming = ref(false)
const understood = ref(false)
const error = ref('')

function message(err: unknown) {
  return err instanceof ApiError ? err.message : (err as Error).message
}

function startConfirm() {
  error.value = ''
  understood.value = false
  confirming.value = true
}

async function submit() {
  if (!understood.value) return
  busy.value = true
  error.value = ''
  try {
    await deleteAccount()
    confirming.value = false
    emit('deleted')
  } catch (err) {
    error.value = message(err)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <section class="account-deletion" aria-labelledby="deletion-heading">
    <h3 id="deletion-heading">{{ t('删除账号', 'Delete account') }}</h3>
    <p class="help">
      {{ t(
        '确认后，账号、草稿、设置、运行记录和归档会立即从在线数据中删除，无法恢复，也无法撤回。已有备份可能在 7 天保留窗口内仍含该账号数据。',
        'Once you confirm, your account, drafts, settings, runs, and archives are deleted from live data immediately. This cannot be recovered or withdrawn. Existing backups may still contain this account for their 7-day retention window.',
      ) }}
    </p>

    <template v-if="confirming">
      <label class="field">
        <input v-model="understood" type="checkbox" :disabled="busy" />
        {{ t('我已了解删除后数据无法恢复，且备份可能在 7 天内仍保留该数据。', 'I understand the data cannot be recovered, and backups may keep it for 7 days.') }}
      </label>
      <div class="actions">
        <button type="button" :disabled="busy" @click="confirming = false">{{ t('取消', 'Cancel') }}</button>
        <button type="button" :disabled="busy || !understood" @click="submit">
          {{ t('确认删除账号', 'Confirm account deletion') }}
        </button>
      </div>
    </template>

    <button v-else type="button" :disabled="busy" @click="startConfirm">
      {{ t('删除账号', 'Delete account') }}
    </button>

    <p v-if="error" class="field-error" role="alert">{{ error }}</p>
  </section>
</template>
