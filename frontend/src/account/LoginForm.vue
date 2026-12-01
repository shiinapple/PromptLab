<script setup lang="ts">
// 未登录时显示的账号表单，在三种模式间切换：登录、注册、找回密码（仅在服务端启用邮件时出现）。
import { onMounted, ref } from 'vue'
import { authOptions, forgotPassword, login, register } from '../practice/account'
import { t } from '../model/copy'
import { useRequest } from './useRequest'
import './account-form.css'

type Mode = 'login' | 'register' | 'forgot'

const emit = defineEmits<{ 'signed-in': [registered: boolean] }>()
const email = ref('')
const password = ref('')
const mode = ref<Mode>('login')
const mailEnabled = ref(false)
const { pending, error, notice, run } = useRequest()

onMounted(async () => {
  mailEnabled.value = (await authOptions()).mail
})

/** 切换模式时清掉上一次的反馈和密码，邮箱保留方便继续操作。 */
function setMode(next: Mode) {
  mode.value = next
  error.value = ''
  notice.value = ''
  password.value = ''
}

/** 每种模式对应的提交动作；登录和注册成功后通知外层进入练习。 */
const actions: Record<Mode, () => Promise<void>> = {
  login: async () => { await login(email.value.trim(), password.value); emit('signed-in', false) },
  register: async () => { await register(email.value.trim(), password.value); emit('signed-in', true) },
  forgot: async () => {
    await forgotPassword(email.value.trim())
    notice.value = t('如果该邮箱已注册，重置链接已发出。', 'If this email is registered, a reset link is on its way.')
  },
}

const titles: Record<Mode, [string, string]> = {
  login: ['登录', 'Sign in'],
  register: ['注册', 'Create account'],
  forgot: ['找回密码', 'Reset password'],
}
const submitLabels: Record<Mode, [string, string]> = {
  login: ['登录', 'Sign in'],
  register: ['注册并进入', 'Create and continue'],
  forgot: ['发送重置链接', 'Send reset link'],
}

async function submit() {
  await run(actions[mode.value])
  password.value = ''
}
</script>

<template>
  <section class="panel account-form" aria-labelledby="login-heading">
    <h2 id="login-heading">{{ t(...titles[mode]) }}</h2>
    <form @submit.prevent="submit">
      <label class="field">
        <span>{{ t('邮箱', 'Email') }}</span>
        <input v-model="email" type="email" autocomplete="username" required :disabled="pending">
      </label>
      <label v-if="mode !== 'forgot'" class="field">
        <span>{{ t('密码', 'Password') }}</span>
        <input v-model="password" type="password" :autocomplete="mode === 'register' ? 'new-password' : 'current-password'" required :minlength="mode === 'register' ? 12 : undefined" :maxlength="256" :disabled="pending">
        <small v-if="mode === 'register'" class="hint">{{ t('至少 12 个字符', 'At least 12 characters') }}</small>
      </label>
      <p v-if="error" class="account-feedback error" role="alert">{{ error }}</p>
      <p v-if="notice" class="account-feedback" role="status">{{ notice }}</p>
      <div class="actions">
        <button class="primary" type="submit" :disabled="pending || !email || (mode !== 'forgot' && !password)">
          {{ t(...submitLabels[mode]) }}
        </button>
      </div>
      <p class="switch">
        <button v-if="mode !== 'login'" type="button" class="account-link" :disabled="pending" @click="setMode('login')">
          {{ t('返回登录', 'Back to sign in') }}
        </button>
        <template v-else>
          <button type="button" class="account-link" :disabled="pending" @click="setMode('register')">{{ t('注册', 'Create account') }}</button>
          <button v-if="mailEnabled" type="button" class="account-link" :disabled="pending" @click="setMode('forgot')">{{ t('忘记密码', 'Forgot password') }}</button>
        </template>
      </p>
    </form>
  </section>
</template>

<style scoped>
.switch { margin: var(--space-3) 0 0; display: flex; flex-wrap: wrap; gap: var(--space-3); }
</style>
