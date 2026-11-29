import type { Run, RunMode } from './api'

/** 一次“测试全部用例”中的一个用例。每个用例对应一条独立运行（D21）。 */
export type BatchItem = {
  caseId: string
  runId?: string
  run?: Run
  /** waiting：未开始；running：请求或等待正文中；unsaved：模型已返回但保存失败；skipped：用户停止后未执行。 */
  state: 'waiting' | 'running' | 'unsaved' | 'skipped' | 'done'
}

export type Batch = {
  problemId: string
  version: number
  mode: RunMode
  items: BatchItem[]
}

export type BatchSummary = { total: number; passed: number; failed: number; open: number }

/** 汇总全部用例：已判通过、已判未通过（格式或答案错误），其余为未完成（未运行、停止、失败或等待正文）。 */
export function summarize(batch: Batch): BatchSummary {
  const total = batch.items.length
  let passed = 0
  let failed = 0
  for (const item of batch.items) {
    const verdict = item.run?.verdict
    if (verdict === 'PASSED') passed++
    else if (verdict) failed++
  }
  return { total, passed, failed, open: total - passed - failed }
}
