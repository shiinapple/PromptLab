<script setup lang="ts">
import { ref } from 'vue'
import { session, signIn } from '../lib/session'

const email = ref('')
const password = ref('')
const registering = ref(false)

function submit() {
  signIn(email.value.trim(), password.value, registering.value).then(() => {
    password.value = ''
  })
}
</script>

<template>
  <section class="login">
    <h1>{{ registering ? '创建账号' : '登录' }}</h1>
    <p class="muted sub">{{ registering ? '注册后无需邮箱验证即可练习。' : '登录后可以运行题目、保存提交记录。' }}</p>
    <form @submit.prevent="submit">
      <label class="field">
        <span class="field-label">邮箱</span>
        <input v-model="email" type="email" autocomplete="username" required :disabled="session.busy" />
      </label>
      <label class="field">
        <span class="field-label">密码<small v-if="registering">至少 12 个字符</small></span>
        <input
          v-model="password"
          type="password"
          :autocomplete="registering ? 'new-password' : 'current-password'"
          required
          :minlength="registering ? 12 : undefined"
          :maxlength="256"
          :disabled="session.busy"
        />
      </label>
      <p v-if="session.error" class="error" role="alert">{{ session.error }}</p>
      <button class="btn primary wide" type="submit" :disabled="session.busy || !email || !password">
        {{ registering ? '注册并进入' : '登录' }}
      </button>
    </form>
    <button class="text-btn switch" type="button" :disabled="session.busy" @click="registering = !registering; session.error = ''">
      {{ registering ? '已有账号？登录' : '没有账号？注册' }}
    </button>
  </section>
</template>
