<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { errorMessage } from '../practice/api'
import { checkPrefs, DEFAULT_PREFS, type Locale, type Settings } from '../practice/settings'
import { readSettings, saveSettings } from '../practice/settingsApi'
import { removeAccount } from '../lib/session'

const form = reactive({
  locale: 'zh-CN' as Locale,
  fontSize: DEFAULT_PREFS.fontSize as number,
  tabSize: DEFAULT_PREFS.tabSize as number,
  wordWrap: DEFAULT_PREFS.wordWrap as boolean,
})
const loading = ref(true)
const busy = ref(false)
const error = ref('')
const notice = ref('')

function apply(s: Settings) {
  form.locale = s.locale
  form.fontSize = s.editorPrefs.fontSize ?? DEFAULT_PREFS.fontSize
  form.tabSize = s.editorPrefs.tabSize ?? DEFAULT_PREFS.tabSize
  form.wordWrap = s.editorPrefs.wordWrap ?? DEFAULT_PREFS.wordWrap
}

onMounted(async () => {
  try {
    apply(await readSettings())
  } catch (err) {
    error.value = errorMessage(err)
  } finally {
    loading.value = false
  }
})

async function save() {
  error.value = ''
  notice.value = ''
  const size = Number(form.fontSize)
  const tab = Number(form.tabSize)
  const invalid = checkPrefs(size, tab)
  if (invalid === 'fontSize') return (error.value = '字号须为 12–32 的整数。')
  if (invalid === 'tabSize') return (error.value = 'Tab 宽度须为 2–8 的整数。')
  busy.value = true
  try {
    const saved = await saveSettings({ locale: form.locale, editorPrefs: { fontSize: size, tabSize: tab, wordWrap: form.wordWrap } })
    apply(saved)
    notice.value = '偏好已保存，返回题目后生效。'
  } catch (err) {
    error.value = errorMessage(err)
  } finally {
    busy.value = false
  }
}

// 账号删除：需要勾选确认，删除后立即撤销会话。
const confirming = ref(false)
const understood = ref(false)
const deleting = ref(false)
const deleteError = ref('')

async function deleteNow() {
  if (!understood.value) return
  deleting.value = true
  deleteError.value = ''
  try {
    await removeAccount()
    location.hash = '#/'
  } catch (err) {
    deleteError.value = errorMessage(err)
  } finally {
    deleting.value = false
  }
}
</script>

<template>
  <section class="page">
    <h1>设置</h1>

    <p v-if="loading" class="muted">正在读取偏好…</p>
    <form v-else class="settings" @submit.prevent="save">
      <h2 class="group">界面与编辑器</h2>
      <label class="row">
        <span>题目语言</span>
        <select v-model="form.locale" :disabled="busy">
          <option value="zh-CN">简体中文</option>
          <option value="en">English</option>
        </select>
      </label>
      <p class="hint">目前只影响题目内容的语言，界面文字仍为中文。</p>
      <label class="row">
        <span>编辑器字号</span>
        <input v-model.number="form.fontSize" type="number" min="12" max="32" step="1" :disabled="busy" />
      </label>
      <label class="row">
        <span>Tab 宽度</span>
        <input v-model.number="form.tabSize" type="number" min="2" max="8" step="1" :disabled="busy" />
      </label>
      <label class="row">
        <span>自动换行</span>
        <input v-model="form.wordWrap" type="checkbox" :disabled="busy" />
      </label>

      <p v-if="error" class="error" role="alert">{{ error }}</p>
      <p v-if="notice" class="notice-ok" role="status">{{ notice }}</p>
      <div class="actions">
        <button class="btn primary" type="submit" :disabled="busy">保存偏好</button>
      </div>
    </form>

    <section class="danger">
      <h2 class="group">删除账号</h2>
      <p class="hint">
        确认后，账号、草稿、设置、运行记录和归档会立即从在线数据中删除，无法恢复，也无法撤回。已有备份可能在 7 天保留窗口内仍含该账号数据。
      </p>
      <template v-if="confirming">
        <label class="confirm">
          <input v-model="understood" type="checkbox" :disabled="deleting" />
          我已了解删除后数据无法恢复，且备份可能在 7 天内仍保留该数据。
        </label>
        <p v-if="deleteError" class="error" role="alert">{{ deleteError }}</p>
        <div class="actions">
          <button class="btn" type="button" :disabled="deleting" @click="confirming = false">取消</button>
          <button class="btn danger-btn" type="button" :disabled="deleting || !understood" @click="deleteNow">确认删除账号</button>
        </div>
      </template>
      <div v-else class="actions">
        <button class="btn danger-btn" type="button" @click="confirming = true; understood = false">删除账号…</button>
      </div>
    </section>
  </section>
</template>
