import vue from '@vitejs/plugin-vue'
import { defineConfig, loadEnv } from 'vite'

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, '.', 'PROMPT_PRACTICE_')
  const apiPort = env.PROMPT_PRACTICE_API_PORT ?? '18080'

  return {
    // 相对资源路径：部署到任意路径（根路径或子路径）都能加载
    base: './',
    plugins: [vue()],
    server: {
      host: '127.0.0.1',
      port: 5174,
      proxy: {
        '^/api(?:/|\\?|$)': `http://127.0.0.1:${apiPort}`,
      },
    },
  }
})
