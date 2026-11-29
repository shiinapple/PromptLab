import { ref } from 'vue'
import { ApiError, readRun, submitResult, type Run } from './api'
import { checkOutput } from './d0'
import { judgeRun, rulesFor } from './rules'
import type { Feedback } from './useFeedback'

/** 手动运行（D0）：网页只保存一个文字框的内容（带 runId 的 JSON 数组）；提交时按 runId 拆分并逐条判题（D21）。 */
export function useManualRun(feedback: Feedback, guardKey: (text: string) => void) {
  const pasted = ref('')

  function reset() {
    pasted.value = ''
  }

  /** 逐个提交已解析的正文。某个用例失败不影响其他用例；成功的结果通过 onSaved 回填。 */
  async function gradeAll(runs: Run[], outputs: Map<string, string>, onSaved: (run: Run) => void) {
    let failure: unknown
    for (const pending of runs) {
      try {
        const output = checkOutput(outputs.get(pending.runId) ?? '')
        guardKey(output)
        const judgement = judgeRun(await rulesFor(pending.problemId, pending.version), pending.caseId, output)
        const saved = await submitResult(pending.runId, { status: 'COMPLETED', rawOutput: output, judgement })
        onSaved(saved)
      } catch (err) {
        if (err instanceof ApiError && (err.code === 'RUN_EXPIRED' || err.code === 'RESULT_CONFLICT')) {
          onSaved(await readRun(pending.runId).catch(() => pending))
        }
        failure ??= err
      }
    }
    if (failure) throw failure
  }

  return { pasted, reset, gradeAll }
}
