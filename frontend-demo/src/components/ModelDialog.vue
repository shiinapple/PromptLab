<script setup lang="ts">
import { reactive, ref } from 'vue'
import { connection, profile, syncProfile, transport } from '../lib/session'
import { ModelError } from '../model/direct'
import { modelMessage } from '../model/copy'

const emit = defineEmits<{ close: [] }>()
const current = connection.profile
const form = reactive({
  name: current?.name ?? '',
  base: current?.base ?? '',
  model: current?.model ?? '',
  stream: current?.stream ?? false,
  key: '',
  remember: connection.remember,
})
const error = ref('')
const testing = ref(false)
const testResult = ref('')

/** 用当前填写的地址和 Key 发一条很短的测试请求（会消耗该服务的少量额度）。 */
async function test() {
  testing.value = true
  testResult.value = ''
  const base = form.base.trim()
  try {
    await transport.test({ base, key: form.key.trim() || connection.getKey(base) }, form.model.trim(), { signal: new AbortController().signal })
    testResult.value = '连接正常，模型已返回内容。'
  } catch (err) {
    testResult.value = modelMessage(err instanceof ModelError ? err : new ModelError('PROTOCOL_ERROR'))
  } finally {
    testing.value = false
  }
}

function save() {
  error.value = ''
  try {
    const ok = connection.save({ name: form.name.trim() || 'default', base: form.base.trim(), model: form.model.trim(), stream: form.stream }, form.key.trim(), form.remember)
    if (!ok) error.value = '保存失败：浏览器存储不可用，Key 只保留在本次页面中。'
    syncProfile()
    if (ok) emit('close')
  } catch (err) {
    error.value = '配置无效：请检查 Base URL、Model ID 和 Key，且 Base URL 不能指向本站。'
  }
}

function forget() {
  connection.remove()
  syncProfile()
  emit('close')
}
</script>

<template>
  <div class="modal-mask" @click.self="$emit('close')">
    <form class="modal" @submit.prevent="save" @keydown.esc="$emit('close')">
      <header class="modal-head">
        <h2>模型设置</h2>
        <button class="icon-btn" type="button" aria-label="关闭" @click="$emit('close')">×</button>
      </header>
      <label class="field">
        <span class="field-label">API 前缀（Base URL）</span>
        <input v-model="form.base" placeholder="https://api.example.com/v1" required />
      </label>
      <label class="field">
        <span class="field-label">Model ID</span>
        <input v-model="form.model" placeholder="your-model-id" required />
      </label>
      <label class="field">
        <span class="field-label">API Key<small v-if="connection.remember || profile">已保存在本次会话，留空则不变</small></span>
        <input v-model="form.key" type="password" autocomplete="off" placeholder="sk-…" />
      </label>
      <div class="checks-row">
        <label><input v-model="form.stream" type="checkbox" /> 流式响应</label>
        <label><input v-model="form.remember" type="checkbox" /> 本次浏览器会话记住 Key</label>
      </div>
      <p class="note">请求由浏览器直接发送到你填写的服务，可能产生该服务的费用。Key 不会发送给本站。</p>
      <p v-if="testResult" class="note" role="status">{{ testResult }}</p>
      <p v-if="error" class="error" role="alert">{{ error }}</p>
      <footer class="modal-foot">
        <button class="text-btn" type="button" @click="forget">清除配置</button>
        <button class="btn" type="button" :disabled="testing || !form.base || !form.model" @click="test">{{ testing ? '测试中…' : '测试连接' }}</button>
        <span class="spacer" />
        <button class="btn" type="button" @click="$emit('close')">取消</button>
        <button class="btn primary" type="submit">保存</button>
      </footer>
    </form>
  </div>
</template>
