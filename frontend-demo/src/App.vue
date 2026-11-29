<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import TopBar from './components/TopBar.vue'
import ProblemList from './components/ProblemList.vue'
import Workspace from './components/Workspace.vue'
import ModelDialog from './components/ModelDialog.vue'
import LoginScreen from './components/LoginScreen.vue'
import SettingsPage from './components/SettingsPage.vue'
import ArchivePage from './components/ArchivePage.vue'
import { bootstrap, session } from './lib/session'

const hash = ref(location.hash)
const onHash = () => { hash.value = location.hash }
onMounted(() => {
  window.addEventListener('hashchange', onHash)
  bootstrap()
})
onUnmounted(() => window.removeEventListener('hashchange', onHash))

const route = computed(() => {
  const problem = hash.value.match(/^#\/problem\/(\w+)/)
  if (problem) return { name: 'problem' as const, id: problem[1] }
  if (hash.value === '#/settings') return { name: 'settings' as const, id: '' }
  if (hash.value === '#/archive') return { name: 'archive' as const, id: '' }
  return { name: 'list' as const, id: '' }
})
const modelOpen = ref(false)
</script>

<template>
  <div class="app">
    <TopBar :problem-id="route.name === 'problem' ? route.id : null" :active="route.name" @open-model="modelOpen = true" />
    <main class="main">
      <p v-if="session.state === 'loading'" class="not-found muted">加载中…</p>
      <LoginScreen v-else-if="session.state === 'guest'" />
      <template v-else>
        <Workspace v-if="route.name === 'problem'" :key="route.id" :problem-id="route.id" @open-model="modelOpen = true" />
        <SettingsPage v-else-if="route.name === 'settings' && session.state === 'user'" />
        <ArchivePage v-else-if="route.name === 'archive' && session.state === 'user'" />
        <ProblemList v-else />
      </template>
    </main>
    <ModelDialog v-if="modelOpen" @close="modelOpen = false" />
  </div>
</template>
