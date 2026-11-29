import { createRun, submitResult, type Problem, type Run, type RunResult } from '../practice/api'
import { archiveRun, type Submission } from '../practice/account'
import { checkOutput, makeRequest } from '../practice/d0'
import { ModelError } from '../model/direct'
import type { ConnectionProfile } from '../model/connection'
import { connection, transport } from './session'

/** 直连：先创建运行（冻结消息），由浏览器请求模型，再把正文交给后端判题。 */
export async function runDirect(problem: Problem, caseId: string, text: string, p: ConnectionProfile, options: { signal: AbortSignal; onText: (t: string) => void }): Promise<Run> {
  const run = await createRun(problem, caseId, text, 'DIRECT', crypto.randomUUID())
  const started = performance.now()
  let result: RunResult
  try {
    const rawOutput = await transport.complete({ base: p.base, key: connection.getKey(p.base) }, {
      model: p.model, stream: p.stream, messages: run.messages,
    }, options)
    result = {
      status: 'COMPLETED',
      rawOutput,
      reported: { modelId: p.model, finishReason: 'stop', durationMs: Math.round(performance.now() - started) },
    }
  } catch (err) {
    const failure = err instanceof ModelError ? err : new ModelError('PROTOCOL_ERROR')
    result = failure.code === 'CANCELED' ? { status: 'CANCELED' } : { status: 'FAILED', failureCode: failure.failureCode }
  }
  return submitResult(run.runId, result)
}

/** 手动：先创建运行并给出请求内容；用户在外部工具执行后粘贴正文。 */
export const createManualRun = (problem: Problem, caseId: string, text: string) =>
  createRun(problem, caseId, text, 'D0', crypto.randomUUID())

export const manualRequestJson = (run: Run) => JSON.stringify(makeRequest(run.messages, 'YOUR_MODEL', false), null, 2)

export function submitManual(run: Run, raw: string): Promise<Run> {
  return submitResult(run.runId, { status: 'COMPLETED', rawOutput: checkOutput(raw) })
}

export const archive = (runId: string): Promise<Submission> => archiveRun(runId)
