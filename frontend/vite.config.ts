import vue from '@vitejs/plugin-vue'
import { defineConfig, loadEnv } from 'vite'
import contentEditor from './dev/content-editor-plugin'

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, '.', 'PROMPT_PRACTICE_')
  const apiPort = env.PROMPT_PRACTICE_API_PORT ?? '18080'

  return {
    // 仅开发服务器启用：/dev/content-editor.html 读写 content/problems（生产构建不包含）
    plugins: [vue(), contentEditor()],
    server: {
      host: '127.0.0.1',
      proxy: {
        '^/api(?:/|\\?|$)': `http://127.0.0.1:${apiPort}`,
      },
    },
  }
})
