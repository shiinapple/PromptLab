import { ref } from 'vue'
import { errorMessage } from '../practice/api'

/**
 * 账号表单共用的请求状态：pending 控制按钮禁用，error / notice 是表单下方的一行反馈。
 * run() 会先清空上次反馈，再执行任务并把异常转成本地化错误文案。
 */
export function useRequest() {
  const pending = ref(false)
  const error = ref('')
  const notice = ref('')

  async function run(task: () => Promise<void>) {
    pending.value = true
    error.value = ''
    notice.value = ''
    try {
      await task()
    } catch (err) {
      error.value = errorMessage(err)
    } finally {
      pending.value = false
    }
  }

  return { pending, error, notice, run }
}
