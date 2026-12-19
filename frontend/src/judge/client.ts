import type { Problem } from '../practice/api'
import { t } from '../i18n/locale.ts'
import type { JudgeResult } from './judge.ts'

/** 正则表达式由题包提供。在独立线程运行，超时则终止，不覆盖用户原文。 */
export function evaluateCase(problem: Problem, caseId: string, raw: string) {
  const selected = problem.cases.find(item => item.caseId === caseId)
  if (!selected?.assertions) throw new Error(t('缺少判题规则，请刷新题目。','Refresh to load the rules.'))
  const plan = { assertions: selected.assertions, outputMode: problem.outputMode, schema: problem.schema }
  return new Promise<JudgeResult & {score:number}>((resolve,reject) => {
    const worker = new Worker(new URL('./worker.ts', import.meta.url), { type: 'module' })
    const timer = setTimeout(fail, 4000)
    function close() { clearTimeout(timer); worker.terminate() }
    function fail() {
      close()
      reject(new Error(t('判题未完成，请检查输出长度和题目规则。','Grading failed. Check the output length and rules.')))
    }
    worker.onerror = fail
    worker.onmessage = ({ data }) => {
      if (!data) return fail()
      close()
      resolve(data)
    }
    worker.postMessage({ raw, plan: JSON.parse(JSON.stringify(plan)) })
  })
}
