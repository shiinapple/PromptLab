<script setup lang="ts">
import { computed } from 'vue'
import { profile, session, signOut } from '../lib/session'
import { validModel } from '../model/connection'

defineProps<{ problemId: string | null; active: string }>()
defineEmits<{ openModel: [] }>()

const configured = computed(() => !!profile.value && validModel(profile.value.model))
</script>

<template>
  <header class="topbar">
    <div class="topbar-left">
      <a class="brand" href="#/">Prompt<span>Practice</span></a>
      <nav class="nav">
        <a href="#/" :class="{ active: active === 'list' || active === 'problem' }">题库</a>
        <a v-if="session.state === 'user'" href="#/archive" :class="{ active: active === 'archive' }">归档</a>
        <a v-if="session.state === 'user'" href="#/settings" :class="{ active: active === 'settings' }">设置</a>
      </nav>
    </div>
    <div class="topbar-right">
      <!-- 以后放用户入口等右上角按钮 -->
      <span v-if="session.state === 'user'" class="user">{{ session.email }}</span>
      <button v-if="session.state === 'user'" class="text-btn light" type="button" @click="signOut">退出</button>
      <button class="model-btn" :class="{ on: configured }" type="button" @click="$emit('openModel')">
        <i class="dot" />
        {{ configured ? profile?.model : '配置模型' }}
      </button>
    </div>
  </header>
</template>
