<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { authOptions, resendVerification, resetPassword, verifyEmail, type Profile } from '../practice/account'
import { errorMessage } from '../practice/api'
import { t } from '../model/copy'

/** 处理邮件里的 #verify= / #reset= 链接，并在已登录但未验证时提示重新发送。 */
const props = defineProps<{ profile?: Profile }>()
const emit = defineEmits<{ verified: []; 'password-reset': [] }>()

const mailEnabled = ref(false)
const resetToken = ref('')
const password = ref('')
const pending = ref(false)
const error = ref('')
const notice = ref('')
const resent = ref(false)

/** 读取并立即从地址栏移除链接里的令牌，避免留在历史记录或被分享出去。 */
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
      notice.value = t('邮箱已验证。', 'Your email is verified.')
      emit('verified')
    })
  }
})

async function run(task: () => Promise<void>) {
  pending.value = true
  error.value = ''
  notice.value = ''
  try {
    await task()
  } catch (err) {
    error.value = errorMessage(err)
  } finally {
    pending.value = false
  }
}

const submitReset = () => run(async () => {
  await resetPassword(resetToken.value, password.value)
  resetToken.value = ''
  password.value = ''
  notice.value = t('密码已更新，所有设备已退出登录。请用新密码登录。', 'Password updated and every device signed out. Sign in with the new password.')
  emit('password-reset')
})

const resend = () => run(async () => {
  await resendVerification()
  resent.value = true
  notice.value = t('验证邮件已发送，请查收（1 分钟内只会发送一封）。', 'Verification email sent. Check your inbox (at most one per minute).')
})
</script>

<template>
  <section v-if="resetToken" class="panel email-links" aria-labelledby="reset-heading">
    <h2 id="reset-heading">{{ t('设置新密码', 'Choose a new password') }}</h2>
    <form @submit.prevent="submitReset">
      <label class="field">
        <span>{{ t('新密码', 'New password') }}</span>
        <input v-model="password" type="password" autocomplete="new-password" required minlength="12" maxlength="256" :disabled="pending">
        <small class="hint">{{ t('至少 12 个字符。', 'At least 12 characters.') }}</small>
      </label>
      <p v-if="error" class="feedback error" role="alert">{{ error }}</p>
      <div class="actions">
        <button class="primary" type="submit" :disabled="pending || password.length < 12">{{ t('更新密码', 'Update password') }}</button>
        <button type="button" :disabled="pending" @click="resetToken = ''">{{ t('取消', 'Cancel') }}</button>
      </div>
    </form>
  </section>
  <template v-else>
    <p v-if="error" class="feedback error email-links" role="alert">{{ error }}</p>
    <p v-if="notice" class="feedback email-links" role="status">{{ notice }}</p>
    <p v-else-if="mailEnabled && props.profile && !props.profile.emailVerified && !resent" class="feedback email-links unverified" role="status">
      {{ t('邮箱尚未验证。验证后才能可靠地找回密码。', 'Your email is not verified yet. Verify it so you can recover your password.') }}
      <button type="button" class="link" :disabled="pending" @click="resend">{{ t('重新发送验证邮件', 'Resend verification email') }}</button>
    </p>
  </template>
</template>

<style scoped>
.email-links { max-width: 40rem; margin: var(--space-3) auto; }
section.email-links { max-width: 22rem; margin: var(--space-6) auto; }
.field { display: grid; gap: var(--space-1); margin-bottom: var(--space-3); }
.field input { padding: var(--space-2) var(--space-3); border: 1px solid var(--color-line); border-radius: var(--radius-control); font: inherit; color: inherit; background: var(--color-field); }
.hint { color: var(--color-muted-ink); font-size: 0.875rem; }
.actions { display: flex; gap: var(--space-2); }
.link { background: none; border: 0; padding: 0; margin-left: var(--space-2); color: inherit; text-decoration: underline; cursor: pointer; font: inherit; }
.feedback { border-radius: var(--radius-control); padding: var(--space-2) var(--space-3); }
.feedback.error { color: var(--color-error-text); background: var(--color-error-surface); }
</style>
