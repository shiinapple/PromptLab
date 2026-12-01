<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ApiError } from '../practice/api'
import { authOptions, changeEmail, changePassword, updateDisplayName, type Profile } from '../practice/account'
import { t } from '../model/copy'

/** 账号资料设置：昵称、密码、邮箱三个小表单，各自独立提交、独立提示。 */
const props = defineProps<{ profile: Profile }>()
const emit = defineEmits<{ profile: [profile: Profile] }>()

type Form = { busy: boolean; error: string; notice: string }
const forms = reactive<Record<'name' | 'password' | 'email', Form>>({
  name: { busy: false, error: '', notice: '' },
  password: { busy: false, error: '', notice: '' },
  email: { busy: false, error: '', notice: '' },
})
const displayName = ref(props.profile.displayName ?? '')
const currentPassword = ref('')
const newPassword = ref('')
const email = ref(props.profile.email)
const emailPassword = ref('')
const mailEnabled = ref(false)

onMounted(async () => {
  mailEnabled.value = (await authOptions()).mail
})

/** 统一的提交流程：清空提示、置忙、捕获错误文案。 */
async function run(key: keyof typeof forms, work: () => Promise<string>) {
  const form = forms[key]
  form.error = ''
  form.notice = ''
  form.busy = true
  try {
    form.notice = await work()
  } catch (err) {
    form.error = err instanceof ApiError ? err.message : (err as Error).message
  } finally {
    form.busy = false
  }
}

const saveName = () =>
  run('name', async () => {
    const next = await updateDisplayName(displayName.value)
    displayName.value = next.displayName ?? ''
    emit('profile', next)
    return t('昵称已保存。', 'Nickname saved.')
  })

const savePassword = () =>
  run('password', async () => {
    await changePassword(currentPassword.value, newPassword.value)
    currentPassword.value = ''
    newPassword.value = ''
    return t('密码已修改，其他设备已退出登录。', 'Password changed. Other devices were signed out.')
  })

const saveEmail = () =>
  run('email', async () => {
    const next = await changeEmail(email.value, emailPassword.value)
    emailPassword.value = ''
    emit('profile', next)
    return mailEnabled.value
      ? t('邮箱已修改，验证邮件已发送到新地址。', 'Email changed. A verification message was sent to the new address.')
      : t('邮箱已修改。', 'Email changed.')
  })
</script>

<template>
  <div class="account-settings">
    <h3>{{ t('账号', 'Account') }}</h3>
    <form id="name-form" @submit.prevent="saveName">
      <label class="field">
        {{ t('昵称', 'Nickname') }}
        <input id="display-name" v-model="displayName" type="text" maxlength="40" :placeholder="t('留空则显示邮箱', 'Leave empty to show your email')" :disabled="forms.name.busy" />
      </label>
      <p v-if="forms.name.error" class="field-error" role="alert">{{ forms.name.error }}</p>
      <p v-if="forms.name.notice" class="help" role="status">{{ forms.name.notice }}</p>
      <button type="submit" :disabled="forms.name.busy">{{ t('保存昵称', 'Save nickname') }}</button>
    </form>
    <form id="email-form" @submit.prevent="saveEmail">
      <label class="field">
        {{ t('邮箱', 'Email') }}
        <input id="new-email" v-model="email" type="email" autocomplete="email" :disabled="forms.email.busy" />
      </label>
      <label class="field">
        {{ t('当前密码（确认身份）', 'Current password (to confirm)') }}
        <input id="email-password" v-model="emailPassword" type="password" autocomplete="current-password" :disabled="forms.email.busy" />
      </label>
      <p v-if="mailEnabled && !profile.emailVerified" class="help">{{ t('当前邮箱尚未验证。', 'Your current email is not verified yet.') }}</p>
      <p v-if="forms.email.error" class="field-error" role="alert">{{ forms.email.error }}</p>
      <p v-if="forms.email.notice" class="help" role="status">{{ forms.email.notice }}</p>
      <button type="submit" :disabled="forms.email.busy || !emailPassword">{{ t('修改邮箱', 'Change email') }}</button>
    </form>
    <form id="password-form" @submit.prevent="savePassword">
      <label class="field">
        {{ t('当前密码', 'Current password') }}
        <input id="current-password" v-model="currentPassword" type="password" autocomplete="current-password" :disabled="forms.password.busy" />
      </label>
      <label class="field">
        {{ t('新密码（12–256 个字符）', 'New password (12–256 characters)') }}
        <input id="new-password" v-model="newPassword" type="password" autocomplete="new-password" :disabled="forms.password.busy" />
      </label>
      <p v-if="forms.password.error" class="field-error" role="alert">{{ forms.password.error }}</p>
      <p v-if="forms.password.notice" class="help" role="status">{{ forms.password.notice }}</p>
      <button type="submit" :disabled="forms.password.busy || !currentPassword || !newPassword">{{ t('修改密码', 'Change password') }}</button>
    </form>
  </div>
</template>
