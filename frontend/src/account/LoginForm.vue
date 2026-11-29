<script setup lang="ts">
import { ref } from 'vue'
import { login, register } from '../practice/account'
import { ApiError } from '../practice/api'
import { t } from '../model/copy'

const emit = defineEmits<{ 'signed-in': [] }>()
const email = ref('')
const password = ref('')
const pending = ref(false)
const error = ref('')
const registering = ref(false)

function toggleMode() {
  registering.value = !registering.value
  error.value = ''
  password.value = ''
}

async function submit() {
  pending.value = true
  error.value = ''
  try {
    if (registering.value) {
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
    <h2 id="login-heading">{{ registering ? t('注册', 'Create account') : t('登录', 'Sign in') }}</h2>
    <form @submit.prevent="submit">
      <label class="field">
        <span>{{ t('邮箱', 'Email') }}</span>
        <input v-model="email" type="email" autocomplete="username" required :disabled="pending">
      </label>
      <label class="field">
        <span>{{ t('密码', 'Password') }}</span>
        <input v-model="password" type="password" :autocomplete="registering ? 'new-password' : 'current-password'" required :minlength="registering ? 12 : undefined" :maxlength="256" :disabled="pending">
        <small v-if="registering" class="hint">{{ t('至少 12 个字符。注册后无需邮箱验证即可使用。', 'At least 12 characters. No email verification is required.') }}</small>
      </label>
      <p v-if="error" class="feedback error" role="alert">{{ error }}</p>
      <div class="actions">
        <button class="primary" type="submit" :disabled="pending || !email || !password">
          {{ registering ? t('注册并进入', 'Create and continue') : t('登录', 'Sign in') }}
        </button>
      </div>
      <p class="switch">
        <button type="button" class="link" :disabled="pending" @click="toggleMode">
          {{ registering ? t('已有账号？登录', 'Have an account? Sign in') : t('没有账号？注册', 'No account? Create one') }}
        </button>
      </p>
    </form>
  </section>
</template>

<style scoped>
.login { max-width: 22rem; margin: var(--space-6) auto; }
.field { display: grid; gap: var(--space-1); margin-bottom: var(--space-3); }
.field input { padding: var(--space-2) var(--space-3); border: 1px solid var(--color-line); border-radius: var(--radius-control); font: inherit; color: inherit; background: var(--color-field); }
.hint { color: var(--color-muted-ink); font-size: 0.875rem; }
.switch { margin: var(--space-3) 0 0; }
.link { background: none; border: 0; padding: 0; color: inherit; text-decoration: underline; cursor: pointer; font: inherit; }
.feedback { border-radius: var(--radius-control); padding: var(--space-2) var(--space-3); }
.feedback.error { color: var(--color-error-text); background: var(--color-error-surface); }
</style>
