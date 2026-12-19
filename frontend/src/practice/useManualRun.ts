/** 手动运行：导入响应文件或粘贴正文，确认后提交判题。 */
import { ref, type Ref } from 'vue'
import { ApiError, readRun, submitResult, type Run } from './api'
import { checkOutput, importResponse } from './d0'
import type { Feedback } from './useFeedback'
import { t } from '../model/copy'

/** 手动运行（D0）：导入或粘贴正文，确认后提交判题。 */
export function useManualRun(run: Ref<Run | undefined>, feedback: Feedback, guardKey: (text: string) => void, problem: Ref<import('./api').Problem | undefined>) {
  const raw = ref('')
  const confirmed = ref(false)

  function reset() {
    raw.value = ''
    confirmed.value = false
  }

  /** 正文一有变化就要求重新确认。 */
  function edit(value: string) {
    raw.value = value
    confirmed.value = false
  }

  async function importFile(file: File) {
    if (feedback.busy.value) return
    reset()
    await feedback.action(async () => {
      const current = run.value
      const output = await importResponse(file)
      if (run.value !== current) return
      raw.value = output
      feedback.noticeText.value = () => t('已提取完整正文，请确认它属于当前运行。', 'Output imported. Confirm it belongs to this run.')
    })
  }

  async function grade() {
    if (!run.value || run.value.status !== 'PENDING' || !confirmed.value || feedback.busy.value) return
    const frozen = run.value
    const id = frozen.runId
    await feedback.action(async () => {
      try {
        const output = checkOutput(raw.value)
        guardKey(output)
        const saved = await submitResult(frozen, { status: 'COMPLETED', rawOutput: output }, problem.value)
        if (run.value !== frozen) return
        run.value = saved
        confirmed.value = false
      } catch (err) {
        if (err instanceof ApiError && (err.code === 'RUN_EXPIRED' || err.code === 'RESULT_CONFLICT')) {
          const latest = await readRun(id).catch(() => run.value)
          if (run.value === frozen) run.value = latest
        }
        throw err
      }
    })
  }

  return { raw, confirmed, reset, edit, importFile, grade }
}
