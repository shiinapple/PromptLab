import { readProblem } from './api'
import { judge, judgeText, type Assertion, type Check, type OutputMode, type SchemaNode, type Verdict } from '../judge/judge.ts'

/** 判题规则随题包下发（所有者 2026-11-29 决定）。同一题目版本只取一次，失败后允许重试。 */
export type RuleSet = { outputMode: OutputMode; schema?: SchemaNode; assertions: Record<string, Assertion[]> }
export type RunJudgement = { verdict: Verdict; checks: Check[] }

const cache = new Map<string, Promise<RuleSet>>()

export function rulesFor(problemId: string, version: number): Promise<RuleSet> {
  const key = `${problemId}@${version}`
  let hit = cache.get(key)
  if (!hit) {
    hit = readProblem(problemId, 'zh-CN', version).then((detail) => ({
      outputMode: detail.outputMode ?? 'json',
      schema: detail.judge?.schema,
      assertions: Object.fromEntries(detail.cases.map((item) => [item.caseId, item.assertions])),
    }))
    hit.catch(() => cache.delete(key))
    cache.set(key, hit)
  }
  return hit
}

/** 用题包规则判定一条原文。用例不在题包中时直接报错，不当作通过。 */
export function judgeRun(rules: RuleSet, caseId: string, raw: string): RunJudgement {
  const assertions = rules.assertions[caseId]
  if (!assertions) throw new Error(`unknown case ${caseId}`)
  if (rules.outputMode === 'text') {
    const result = judgeText(raw, assertions)
    return { verdict: result.verdict, checks: result.checks }
  }
  if (!rules.schema) throw new Error('json pack without schema')
  const result = judge(raw, rules.schema, assertions)
  return { verdict: result.verdict, checks: result.checks }
}
