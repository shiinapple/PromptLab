/** 判题结果的显示文案：状态标题、检查项名称与失败说明。具体题目的名称由题库下发，这里只放通用文案。 */
import type { Check, CheckName, Grading, Run } from './api'
import type { DirectStage } from './useDirectRun'
import { t } from '../i18n/locale.ts'

export function previewError(code: string, requiredVariables: string[]): string {
  const names = requiredVariables.map(name => `{{${name}}}`).join(t('、', ', '))
  return code === 'EMPTY_SLOT' ? t('请填写 Prompt。', 'Enter a prompt.')
    : code === 'MISSING_VARIABLE' ? t(`请保留 ${names}，以便带入用例。`, `Keep ${names} so the case can be inserted.`)
      : t('Prompt 含有未定义的变量。', 'The prompt uses an undefined variable.')
}

/** 运行结论与状态的文字标签；图标与文字一起展示，不单靠颜色区分。 */
export function statusTitle(status: Run['status'] | Run['verdict']): string {
  switch (status) {
    case 'PENDING': return t('等待导入', 'Awaiting import')
    case 'COMPLETED': return t('已完成', 'Completed')
    case 'FAILED': return t('执行失败', 'Request failed')
    case 'CANCELED': return t('已取消', 'Canceled')
    case 'EXPIRED': return t('已过期', 'Expired')
    case 'PASSED': return t('通过', 'Passed')
    case 'FORMAT_ERROR': return t('格式错误', 'Format error')
    case 'WRONG_ANSWER': return t('答案错误', 'Wrong answer')
    default: return status ?? ''
  }
}

/** 通过为 ✓，失败与错误为 ✕，其余不加符号。 */
export function statusSymbol(verdict: Run['verdict'] | undefined, failed: boolean): string {
  if (verdict === 'PASSED') return '✓'
  if (failed) return '✕'
  return ''
}

export function runTitle(run: Run, stage: DirectStage | undefined, unsaved: boolean, grading?: Grading): string {
  if (run.verdict === 'PASSED' && grading === 'STRUCTURE_ONLY') {
    return t('JSON 格式通过；内容未自动评价', 'JSON format passed. Content was not graded.')
  }
  if (run.mode === 'DIRECT' && run.status === 'PENDING') {
    if (stage === 'request') return t('正在请求模型', 'Requesting model')
    if (stage === 'saving') return t('正在保存结果', 'Saving result')
    if (unsaved) return t('结果待保存', 'Result pending save')
    return t('直连未结束', 'Direct run unfinished')
  }
  return statusTitle(run.verdict ?? run.status)
}

/** 内置检查用固定名称；业务检查用题库下发的名称，缺失时退回检查 ID。 */
export function checkLabel(check: Check, names: CheckName[] = []): string {
  if (check.id === 'schema' && check.path) return check.path
  switch (check.id) {
    case 'json': return t('JSON 语法', 'JSON syntax')
    case 'schema': return t('输出结构', 'Output structure')
    case 'format': return t('输出格式', 'Output format')
    default: return names.find(name => name.id === check.id)?.label ?? check.id
  }
}

export function describeFailure(check: Check): string {
  switch (check.code) {
    case 'INVALID_JSON': {
      const location = check.actual as { line?: number; column?: number }
      return location.line && location.line > 0
        ? t(`第 ${location.line} 行、第 ${location.column} 列附近不是合法 JSON。`,
          `Not valid JSON near line ${location.line}, column ${location.column}.`)
        : t('正文须为一个完整 JSON 对象。', 'The output must be one complete JSON object.')
    }
    case 'TYPE': return t(`${check.path || '/'} 需要 ${check.expected}，实际为 ${check.actual}。`,
      `${check.path || '/'} must be ${check.expected}, but it is ${check.actual}.`)
    case 'REQUIRED': return t(`缺少字段 ${check.path}。`, `Missing field ${check.path}.`)
    case 'BLANK': return t(`${check.path} 不能为空白。`, `${check.path} must not be blank.`)
    case 'EXTRA_FIELD': return t(`${check.path || '/'} 含有额外字段。`, `${check.path || '/'} has an extra field.`)
    case 'ARRAY_SIZE': return t(`需要 ${check.expected} 项，实际 ${check.actual} 项。`,
      `Expected ${check.expected} items, found ${check.actual}.`)
    case 'DUPLICATE_KEY': return t(`有重复的键：${check.expected} 项中只有 ${check.actual} 个不同的值。`,
      `Duplicate keys: ${check.expected} items but only ${check.actual} distinct values.`)
    case 'BOUNDARY_MAPPING': {
      const expected = check.expected as { boundaries: Record<string, boolean> }
      const actual = check.actual as { boundaries: Record<string, boolean | null>; unexpectedCount: number }
      const parts = Object.entries(expected.boundaries).map(([length, value]) => {
        const received = actual.boundaries[length]
        return received === null
          ? t(`缺少 ${length}`, `Missing ${length}`)
          : t(`${length} 应为 ${value}，实际为 ${received}`, `${length} should be ${value}, found ${received}`)
      })
      if (actual.unexpectedCount) parts.push(t(`另有 ${actual.unexpectedCount} 个题目未要求的项`,
        `${actual.unexpectedCount} more items were not requested`))
      return parts.join(t('。', '. ')) + t('。', '.')
    }
    case 'OWNERS': return t('每条待办都要单列，并保留对应负责人。','Keep one named owner per task.')
    case 'QUOTE': return t('请用「」括住逐字摘录的非空原文。','Quote the exact source text inside 「」.')
    case 'CHECKLIST': return t('请逐行列出负责人、日期、数字和结论，每项注明通过或未通过。','List each of the four required checks and its result.')
    case 'AUDIENCE': return t('两个版本都需要正文，顾客版请去掉内部术语。','Fill both versions and remove internal jargon from the customer version.')
    case 'SENTENCE_COUNT': return t(`需要 ${check.expected} 句，实际 ${check.actual} 句。`, `Expected ${check.expected} sentences, got ${check.actual}.`)
    case 'MAX_CHARS': return t(`限 ${check.expected} 字，实际 ${check.actual} 字。`, `Limit: ${check.expected} characters, got ${check.actual}.`)
    case 'MISSING_WORD': return t('缺少或顺序错误。','Missing or out of order. ') + list(check.actual)
    case 'FORBIDDEN_WORD': return t('请去掉以下内容。','Remove the following. ') + list(check.actual)
    case 'EMPTY': return t('至少写一行内容。','Write at least one line.')
    case 'DUPLICATE_LINE': return t('有重复行。','Duplicate lines. ') + list(check.actual)
    case 'WORD_LIST': return t('请只使用指定单词。','Use only the listed words.') + ' ' + show(check.actual)
    case 'ENUM': return t(`${check.path || '/'} 不是允许的取值。`, `${check.path || '/'} is not an allowed value.`)
    case 'ITEMS': return t(`${check.path || '/'} 的项数为 ${check.actual}，${bounds(check.expected)}。`,
      `${check.path || '/'} has ${check.actual} items; ${bounds(check.expected)}.`)
    case 'PATTERN': return t(`${check.path || '/'} 不符合要求的格式。`, `${check.path || '/'} does not match the required format.`)
    case 'PATTERN_LIMIT': return t('格式检查超出计算上限，按不通过处理。', 'The format check hit its computation limit and counts as failed.')
    case 'NOT_EQUAL': return t(`${check.path || '正文'} 应为 ${show(check.expected)}，实际为 ${show(check.actual)}。`,
      `${check.path || 'Output'} should be ${show(check.expected)}, found ${show(check.actual)}.`)
    case 'NOT_ONE_OF': return t(`${check.path || '正文'} 应为 ${list(check.expected)} 之一，实际为 ${show(check.actual)}。`,
      `${check.path || 'Output'} should be one of ${list(check.expected)}, found ${show(check.actual)}.`)
    case 'SET_MISMATCH': {
      const missing = (check.expected as { missing?: unknown[] }).missing ?? []
      const unexpected = (check.actual as { unexpected?: unknown[] }).unexpected ?? []
      const parts = []
      if (missing.length) parts.push(t(`缺少 ${list(missing)}`, `Missing ${list(missing)}`))
      if (unexpected.length) parts.push(t(`多出 ${list(unexpected)}`, `Unexpected ${list(unexpected)}`))
      return (parts.join(t('；', '; ')) || t('集合不一致', 'The sets differ')) + t('。', '.')
    }
    case 'MISSING_TEXT': return t(`缺少内容：${list(check.expected)}。`, `Missing text: ${list(check.expected)}.`)
    case 'FORBIDDEN_TEXT': return t(`不应出现：${list(check.actual)}。`, `Must not contain: ${list(check.actual)}.`)
    case 'LENGTH': {
      const expected = check.expected as { unit?: string; min?: number; max?: number }
      const unit = lengthUnit(expected.unit)
      return typeof check.actual === 'number'
        ? t(`${check.path || '正文'} 为 ${check.actual} ${unit}，${bounds(expected)}。`,
          `${check.path || 'Output'} has ${check.actual} ${unit}; ${bounds(expected)}.`)
        : t(`${check.path || '正文'} 无法按${unit}计数。`, `${check.path || 'Output'} cannot be counted in ${unit}.`)
    }
    case 'RANGE': return t(`${check.path || '/'} 为 ${show(check.actual)}，${bounds(check.expected)}。`,
      `${check.path || '/'} is ${show(check.actual)}; ${bounds(check.expected)}.`)
    case 'FENCE_STRIPPED': return t('正文被 Markdown 代码块包裹，已去掉后判题。下次可要求模型直接输出 JSON。',
      'The output was wrapped in a Markdown code block, which was removed before grading. Ask for bare JSON next time.')
    default: return check.path
  }
}

function show(value: unknown): string {
  if (value === undefined || (typeof value === 'object' && value !== null && !Array.isArray(value) && !Object.keys(value).length)) {
    return t('（缺失）', '(missing)')
  }
  return JSON.stringify(value)
}

function list(value: unknown): string {
  return Array.isArray(value) ? value.map(show).join(t('、', ', ')) : show(value)
}

function bounds(value: unknown): string {
  const { min, max } = (value ?? {}) as { min?: number; max?: number }
  if (min !== undefined && max !== undefined) return t(`要求 ${min} 至 ${max}`, `expected ${min} to ${max}`)
  if (min !== undefined) return t(`要求至少 ${min}`, `expected at least ${min}`)
  return t(`要求至多 ${max}`, `expected at most ${max}`)
}

function lengthUnit(unit: string | undefined): string {
  switch (unit) {
    case 'words': return t('词', 'words')
    case 'lines': return t('行', 'lines')
    case 'items': return t('项', 'items')
    default: return t('字符', 'characters')
  }
}

/** 题库里的分类与难度可以新增；没有译名时直接显示原值。 */
const CATEGORY_NAMES: Record<string, [string, string]> = {
  fundamentals: ['基础', 'Fundamentals'],
  development: ['开发', 'Development'],
  business: ['业务', 'Business'],
  roleplay: ['角色扮演', 'Role play'],
  security: ['安全', 'Security'],
}
const DIFFICULTY_NAMES: Record<string, [string, string]> = {
  beginner: ['入门', 'Beginner'],
  basic: ['基础', 'Basic'],
  intermediate: ['进阶', 'Intermediate'],
  advanced: ['高级', 'Advanced'],
}

export function categoryLabel(value: string): string {
  const names = CATEGORY_NAMES[value]
  return names ? t(names[0], names[1]) : value
}

export function difficultyLabel(value: string): string {
  const names = DIFFICULTY_NAMES[value]
  return names ? t(names[0], names[1]) : value
}
