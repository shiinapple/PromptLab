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
    <p class="sub">{{ t('使用邮箱登录，练习记录会保存在你的账号里。', 'Sign in to keep your practice records.') }}</p>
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
.login { padding: 28px 28px 22px; border-radius: 10px; box-shadow: 0 8px 28px rgba(28, 31, 36, .08); }
.login h2 { font-size: 18px; margin: 0 0 4px; }
.sub { margin: 0 0 18px; color: var(--muted); font-size: 13px; }
.field { display: grid; gap: 6px; margin-bottom: 14px; }
.field > span { font-size: 12px; color: var(--muted); }
.field input { height: 38px; padding: 0 12px; border: 1px solid var(--line); border-radius: 6px; font: inherit; color: inherit; background: var(--panel); outline: none; }
.field input:focus { border-color: var(--accent); box-shadow: 0 0 0 3px rgba(240, 160, 32, .15); }
.hint { color: var(--muted); font-size: 12px; line-height: 1.5; }
.actions { margin-top: 6px; }
.actions button { width: 100%; height: 38px; font-size: 14px; }
.switch { margin: 16px 0 0; text-align: center; font-size: 13px; }
.link { background: none; border: 0; padding: 0; height: auto; color: var(--muted); text-decoration: underline; cursor: pointer; font: inherit; }
.link:hover:not(:disabled) { color: var(--text); }
.feedback { border-radius: 6px; padding: 8px 12px; font-size: 13px; margin: 0 0 12px; }
.feedback.error { color: var(--bad); background: var(--bad-bg); }
</style>
