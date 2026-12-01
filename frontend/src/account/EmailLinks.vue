<script setup lang="ts">
// 邮件相关的页面部分：
// 1. 打开 #verify=<token> 链接时自动验证邮箱；
// 2. 打开 #reset=<token> 链接时显示“设置新密码”表单；
// 3. 已登录但邮箱未验证时，显示一行提示和“重新发送”。
import { onMounted, ref } from 'vue'
import { authOptions, resendVerification, resetPassword, verifyEmail, type Profile } from '../practice/account'
import { t } from '../model/copy'
import { useRequest } from './useRequest'
import './account-form.css'

const props = defineProps<{ profile?: Profile }>()
const emit = defineEmits<{ verified: []; 'password-reset': [] }>()

const mailEnabled = ref(false)
const resetToken = ref('')
const password = ref('')
const resent = ref(false)
const { pending, error, notice, run } = useRequest()

/** 读取地址栏里的邮件令牌，并立即从地址栏移除，避免留在历史记录或被分享出去。 */
function takeLink(): { kind: 'verify' | 'reset'; token: string } | undefined {
  const match = /^#(verify|reset)=([A-Za-z0-9_-]{1,256})$/.exec(location.hash)
  if (!match) return undefined
  history.replaceState(history.state, '', location.pathname + location.search)
  return { kind: match[1] as 'verify' | 'reset', token: match[2] }
}

onMounted(async () => {
  const link = takeLink()
  mailEnabled.value = (await authOptions()).mail
  if (link?.kind === 'reset') resetToken.value = link.token
  if (link?.kind === 'verify') {
    await run(async () => {
      await verifyEmail(link.token)
      notice.value = t('邮箱已验证', 'Email verified')
      emit('verified')
    })
  }
})

/** 重置成功后服务端已撤销所有会话，外层据此回到登录界面。 */
const submitReset = () => run(async () => {
  await resetPassword(resetToken.value, password.value)
  resetToken.value = ''
  password.value = ''
  notice.value = t('密码已更新，请重新登录', 'Password updated. Sign in again.')
  emit('password-reset')
})

const resend = () => run(async () => {
  await resendVerification()
  resent.value = true
  notice.value = t('验证邮件已发送', 'Verification email sent')
})
</script>

<template>
  <section v-if="resetToken" class="panel account-form" aria-labelledby="reset-heading">
    <h2 id="reset-heading">{{ t('设置新密码', 'Choose a new password') }}</h2>
    <form @submit.prevent="submitReset">
      <label class="field">
        <span>{{ t('新密码（至少 12 个字符）', 'New password (12+ characters)') }}</span>
        <input v-model="password" type="password" autocomplete="new-password" required minlength="12" maxlength="256" :disabled="pending">
      </label>
      <p v-if="error" class="account-feedback error" role="alert">{{ error }}</p>
      <div class="actions">
        <button class="primary" type="submit" :disabled="pending || password.length < 12">{{ t('更新密码', 'Update password') }}</button>
        <button type="button" :disabled="pending" @click="resetToken = ''">{{ t('取消', 'Cancel') }}</button>
      </div>
    </form>
  </section>
  <template v-else>
    <p v-if="error" class="account-feedback error banner" role="alert">{{ error }}</p>
    <p v-if="notice" class="account-feedback banner" role="status">{{ notice }}</p>
    <p v-else-if="mailEnabled && props.profile && !props.profile.emailVerified && !resent" class="account-feedback banner">
      {{ t('邮箱未验证', 'Email not verified') }}
      <button type="button" class="account-link" :disabled="pending" @click="resend">{{ t('重新发送', 'Resend') }}</button>
    </p>
  </template>
</template>

<style scoped>
.banner { max-width: 40rem; margin: var(--space-3) auto; display: flex; gap: var(--space-2); align-items: baseline; }
</style>
