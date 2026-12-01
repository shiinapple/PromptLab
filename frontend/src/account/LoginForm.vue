<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { authOptions, forgotPassword, login, register } from '../practice/account'
import { ApiError } from '../practice/api'
import { t } from '../model/copy'

type Mode = 'login' | 'register' | 'forgot'

const emit = defineEmits<{ 'signed-in': [] }>()
const email = ref('')
const password = ref('')
const pending = ref(false)
const error = ref('')
const notice = ref('')
const mode = ref<Mode>('login')
const mailEnabled = ref(false)

onMounted(async () => {
  mailEnabled.value = (await authOptions()).mail
})

function setMode(next: Mode) {
  mode.value = next
  error.value = ''
  notice.value = ''
  password.value = ''
}

async function submit() {
  pending.value = true
  error.value = ''
  notice.value = ''
  try {
    if (mode.value === 'forgot') {
      await forgotPassword(email.value.trim())
      notice.value = t('如果该邮箱已注册，你会在几分钟内收到重置链接（30 分钟内有效）。',
        'If this email is registered, a reset link will arrive in a few minutes (valid for 30 minutes).')
      return
    }
    if (mode.value === 'register') {
      await register(email.value.trim(), password.value)
    } else {
      await login(email.value.trim(), password.value)
    }
    password.value = ''
    emit('signed-in')
  } catch (err) {
    error.value = err instanceof ApiError ? err.message : (err as Error).message
    password.value = ''
  } finally {
    pending.value = false
  }
}
</script>

<template>
  <section class="panel login" aria-labelledby="login-heading">
    <h2 id="login-heading">
      {{ mode === 'register' ? t('注册', 'Create account') : mode === 'forgot' ? t('找回密码', 'Reset password') : t('登录', 'Sign in') }}
    </h2>
    <form @submit.prevent="submit">
      <label class="field">
        <span>{{ t('邮箱', 'Email') }}</span>
        <input v-model="email" type="email" autocomplete="username" required :disabled="pending">
      </label>
      <label v-if="mode !== 'forgot'" class="field">
        <span>{{ t('密码', 'Password') }}</span>
        <input v-model="password" type="password" :autocomplete="mode === 'register' ? 'new-password' : 'current-password'" required :minlength="mode === 'register' ? 12 : undefined" :maxlength="256" :disabled="pending">
        <small v-if="mode === 'register'" class="hint">
          {{ mailEnabled
            ? t('至少 12 个字符。注册后会收到验证邮件，验证前也可以直接使用。', 'At least 12 characters. A verification email follows; you can start before verifying.')
            : t('至少 12 个字符。注册后无需邮箱验证即可使用。', 'At least 12 characters. No email verification is required.') }}
        </small>
      </label>
      <p v-if="error" class="feedback error" role="alert">{{ error }}</p>
      <p v-if="notice" class="feedback" role="status">{{ notice }}</p>
      <div class="actions">
        <button class="primary" type="submit" :disabled="pending || !email || (mode !== 'forgot' && !password)">
          {{ mode === 'register' ? t('注册并进入', 'Create and continue') : mode === 'forgot' ? t('发送重置链接', 'Send reset link') : t('登录', 'Sign in') }}
        </button>
      </div>
      <p class="switch">
        <button v-if="mode !== 'login'" type="button" class="link" :disabled="pending" @click="setMode('login')">
          {{ mode === 'register' ? t('已有账号？登录', 'Have an account? Sign in') : t('返回登录', 'Back to sign in') }}
        </button>
        <template v-else>
          <button type="button" class="link" :disabled="pending" @click="setMode('register')">{{ t('没有账号？注册', 'No account? Create one') }}</button>
          <button v-if="mailEnabled" type="button" class="link" :disabled="pending" @click="setMode('forgot')">{{ t('忘记密码？', 'Forgot password?') }}</button>
        </template>
      </p>
    </form>
  </section>
</template>

<style scoped>
.login { max-width: 22rem; margin: var(--space-6) auto; }
.field { display: grid; gap: var(--space-1); margin-bottom: var(--space-3); }
.field input { padding: var(--space-2) var(--space-3); border: 1px solid var(--color-line); border-radius: var(--radius-control); font: inherit; color: inherit; background: var(--color-field); }
.hint { color: var(--color-muted-ink); font-size: 0.875rem; }
.switch { margin: var(--space-3) 0 0; display: flex; flex-wrap: wrap; gap: var(--space-3); }
.link { background: none; border: 0; padding: 0; color: inherit; text-decoration: underline; cursor: pointer; font: inherit; }
.feedback { border-radius: var(--radius-control); padding: var(--space-2) var(--space-3); }
.feedback.error { color: var(--color-error-text); background: var(--color-error-surface); }
</style>
