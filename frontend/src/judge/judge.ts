// 前端判题引擎。规则与 Java 版 JudgeService 一致（已删除服务端判题后，本文件是唯一判题实现）：
// 1) 严格 JSON 解析（拒绝重复键、尾随内容、控制字符，不 trim，不修复）
// 2) schema.json 子集校验（object/array/string/boolean/integer，required、properties、items、非空白 pattern）
// 3) 断言（arraySize、uniqueBy、mapEquals），按题包声明执行，不执行任意代码。
// 输出原文不做任何修改。

export type Verdict = 'PASSED' | 'FORMAT_ERROR' | 'WRONG_ANSWER'

export interface Check {
  id: string
  path: string
  status: 'PASS' | 'FAIL'
  code: string
  expected: unknown
  actual: unknown
}

export interface JudgeResult {
  verdict: Verdict
  checks: Check[]
}

export type Json = null | boolean | number | string | Json[] | { [key: string]: Json }

export interface SchemaNode {
  type?: string
  pattern?: string
  required?: string[]
  properties?: Record<string, SchemaNode>
  items?: SchemaNode
}

export interface Assertion {
  id: string
  op: string
  path?: string
  key?: string
  value?: string
  expected?: unknown
  /** text 题参数：sentenceCount 的段数、maxChars 的上限。 */
  equals?: number
  max?: number
  /** text 题参数：containsAll 的词表与大小写开关。 */
  words?: string[]
  caseInsensitive?: boolean
}

export type OutputMode = 'json' | 'text'

export const MAX_OUTPUT_BYTES = 256 * 1024
const MAX_NUMBER_LENGTH = 128
const MAX_DEPTH = 64
const WHITESPACE = new Set([' ', '\t', '\n', '\r'])
const NUMBER = /-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?/y

/** 输出超过上限或结构超限。与 Java 版一样不判题，由界面提示。 */
export class OutputLimitError extends Error {
  constructor() {
    super('OUTPUT_LIMIT')
    this.name = 'OutputLimitError'
  }
}

class JsonSyntaxError extends Error {
  readonly index: number
  constructor(index: number) {
    super('INVALID_JSON')
    this.index = index
  }
}

export type ParseResult = { ok: true; value: Json } | { ok: false; index: number }

/** 严格解析单个 JSON 值。整段必须只有一个值，首尾仅允许 JSON 空白。 */
export function parseStrictJson(raw: string): ParseResult {
  let i = 0
  const bad = (): never => {
    throw new JsonSyntaxError(i)
  }
  const skip = () => {
    while (i < raw.length && WHITESPACE.has(raw[i])) i++
  }
  const expect = (ch: string) => {
    if (raw[i] !== ch) bad()
    i++
  }

  const string = (): string => {
    i++ // 开引号
    let out = ''
    for (;;) {
      const c = raw[i]
      if (c === undefined) bad()
      if (c === '"') {
        i++
        return out
      }
      if (c < ' ') bad()
      if (c === '\\') {
        const e = raw[i + 1]
        if (e === 'u') {
          const hex = raw.slice(i + 2, i + 6)
          if (!/^[0-9a-fA-F]{4}$/.test(hex)) bad()
          out += String.fromCharCode(parseInt(hex, 16))
          i += 6
          continue
        }
        const simple: Record<string, string> = { '"': '"', '\\': '\\', '/': '/', b: '\b', f: '\f', n: '\n', r: '\r', t: '\t' }
        if (e === undefined || !Object.hasOwn(simple, e)) bad()
        out += simple[e]
        i += 2
        continue
      }
      out += c
      i++
    }
  }

  const number = (): number => {
    NUMBER.lastIndex = i
    const match = NUMBER.exec(raw)
    if (!match) return bad()
    if (match[0].length > MAX_NUMBER_LENGTH) throw new OutputLimitError()
    i += match[0].length
    return Number(match[0])
  }

  const array = (depth: number): Json[] => {
    i++ // [
    const out: Json[] = []
    skip()
    if (raw[i] === ']') {
      i++
      return out
    }
    for (;;) {
      skip()
      out.push(value(depth + 1))
      skip()
      if (raw[i] === ',') {
        i++
        continue
      }
      if (raw[i] === ']') {
        i++
        return out
      }
      bad()
    }
  }

  const object = (depth: number): { [key: string]: Json } => {
    i++ // {
    const out: { [key: string]: Json } = Object.create(null)
    const seen = new Set<string>()
    skip()
    if (raw[i] === '}') {
      i++
      return out
    }
    for (;;) {
      skip()
      if (raw[i] !== '"') bad()
      const key = string()
      if (seen.has(key)) bad() // 重复键
      seen.add(key)
      skip()
      expect(':')
      skip()
      out[key] = value(depth + 1)
      skip()
      if (raw[i] === ',') {
        i++
        continue
      }
      if (raw[i] === '}') {
        i++
        return out
      }
      bad()
    }
  }

  const value = (depth: number): Json => {
    if (depth > MAX_DEPTH) throw new OutputLimitError()
    const c = raw[i]
    if (c === '{') return object(depth)
    if (c === '[') return array(depth)
    if (c === '"') return string()
    if (c === 't' && raw.startsWith('true', i)) {
      i += 4
      return true
    }
    if (c === 'f' && raw.startsWith('false', i)) {
      i += 5
      return false
    }
    if (c === 'n' && raw.startsWith('null', i)) {
      i += 4
      return null
    }
    if (c === '-' || (c !== undefined && c >= '0' && c <= '9')) return number()
    return bad()
  }

  try {
    skip()
    const parsed = value(0)
    skip()
    if (i !== raw.length) bad()
    return { ok: true, value: parsed }
  } catch (error) {
    if (error instanceof JsonSyntaxError) return { ok: false, index: error.index }
    throw error
  }
}

function location(raw: string, index: number): { line: number; column: number } {
  const before = raw.slice(0, index)
  return { line: before.split('\n').length, column: index - before.lastIndexOf('\n') }
}

const isObject = (value: Json | undefined): value is { [key: string]: Json } =>
  typeof value === 'object' && value !== null && !Array.isArray(value)

function typeName(value: Json): string {
  if (value === null) return 'NULL'
  if (Array.isArray(value)) return 'ARRAY'
  if (typeof value === 'object') return 'OBJECT'
  if (typeof value === 'string') return 'STRING'
  if (typeof value === 'boolean') return 'BOOLEAN'
  return 'NUMBER'
}

function typeMatches(value: Json, type: string): boolean {
  switch (type) {
    case 'object':
      return isObject(value)
    case 'array':
      return Array.isArray(value)
    case 'integer':
      return typeof value === 'number' && Number.isInteger(value)
    case 'boolean':
      return typeof value === 'boolean'
    case 'string':
      return typeof value === 'string'
    default:
      throw new Error('unregistered schema type')
  }
}

const pass = (id: string, path: string): Check => ({ id, path, status: 'PASS', code: '', expected: {}, actual: {} })
const fail = (id: string, path: string, code: string, expected: unknown, actual: unknown): Check => ({
  id,
  path,
  status: 'FAIL',
  code,
  expected,
  actual,
})

function validate(value: Json, schema: SchemaNode, path: string): Check | null {
  if (Object.keys(schema).length === 0) return null // 空 schema 表示任意值
  const type = schema.type ?? ''
  if (!typeMatches(value, type)) return fail('schema', path, 'TYPE', type, typeName(value))
  if (typeof value === 'string' && schema.pattern !== undefined && !new RegExp(schema.pattern, 'u').test(value)) {
    return fail('schema', path, 'BLANK', schema.pattern, {})
  }
  if (isObject(value)) {
    const properties = schema.properties ?? {}
    const required = new Set(schema.required ?? [])
    for (const key of Object.keys(properties)) {
      if (!(key in value)) {
        if (required.has(key)) return fail('schema', `${path}/${key}`, 'REQUIRED', key, {})
        continue
      }
      const child = validate(value[key], properties[key], `${path}/${key}`)
      if (child) return child
    }
    if (Object.keys(value).some((key) => !Object.hasOwn(properties, key))) {
      return fail('schema', path, 'EXTRA_FIELD', Object.keys(properties), Object.keys(value).length)
    }
  }
  if (Array.isArray(value)) {
    for (let index = 0; index < value.length; index++) {
      const child = validate(value[index], schema.items ?? {}, `${path}/${index}`)
      if (child) return child
    }
  }
  return null
}

/** RFC 6901 JSON Pointer。不存在返回 undefined。 */
function pointer(value: Json | undefined, path: string): Json | undefined {
  if (path === '') return value
  let current: Json | undefined = value
  for (const part of path.slice(1).split('/')) {
    const token = part.replace(/~1/g, '/').replace(/~0/g, '~')
    if (Array.isArray(current)) {
      if (!/^\d+$/.test(token)) return undefined
      current = current[Number(token)]
    } else if (isObject(current) && token in current) {
      current = current[token]
    } else {
      return undefined
    }
    if (current === undefined) return undefined
  }
  return current
}

const rowsAt = (value: Json, path: string): Json[] => {
  const rows = pointer(value, path)
  return Array.isArray(rows) ? rows : []
}

const numberAt = (row: Json, key: string): number => {
  const found = pointer(row, key)
  return typeof found === 'number' ? found : Number.NaN
}

function checkRule(value: Json, input: Assertion): Check {
  const rule = { ...input, path: input.path ?? '' }
  const rows = rowsAt(value, rule.path)
  switch (rule.op) {
    case 'arraySize': {
      const size = Number(rule.expected)
      return rows.length === size
        ? pass(rule.id, rule.path)
        : fail(rule.id, rule.path, 'ARRAY_SIZE', size, rows.length)
    }
    case 'uniqueBy': {
      const seen = new Set<number>()
      let unique = true
      for (const row of rows) {
        const key = numberAt(row, rule.key ?? '')
        if (seen.has(key)) unique = false
        seen.add(key)
      }
      return unique ? pass(rule.id, rule.path) : fail(rule.id, rule.path, 'DUPLICATE_KEY', rows.length, seen.size)
    }
    case 'mapEquals':
      return checkMapping(rule, rows)
    default:
      throw new Error('unregistered judge operation')
  }
}

function checkMapping(rule: Assertion & { path: string }, rows: Json[]): Check {
  const actual = new Map<number, boolean>()
  for (const row of rows) {
    const value = pointer(row, rule.value ?? '')
    actual.set(numberAt(row, rule.key ?? ''), value === true)
  }
  const wanted = (rule.expected ?? {}) as Record<string, unknown>
  const expected: Record<string, boolean> = {}
  const observed: Record<string, boolean | null> = {}
  let extra = actual.size
  for (const [key, want] of Object.entries(wanted)) {
    const got = actual.get(Number(key))
    if (got !== undefined) extra--
    const wantBool = want === true
    if (got !== wantBool) {
      expected[key] = wantBool
      observed[key] = got ?? null
    }
  }
  return Object.keys(expected).length === 0 && extra === 0
    ? pass(rule.id, rule.path)
    : fail(
        rule.id,
        rule.path,
        'BOUNDARY_MAPPING',
        { boundaries: expected, unexpectedCount: 0 },
        { boundaries: observed, unexpectedCount: extra },
      )
}

/** 判题入口。schema 与断言来自题包（版本固定），raw 为模型原文。 */
export function judge(raw: string, schema: SchemaNode, assertions: Assertion[]): JudgeResult {
  if (new TextEncoder().encode(raw).length > MAX_OUTPUT_BYTES) throw new OutputLimitError()
  const parsed = parseStrictJson(raw)
  if (!parsed.ok) {
    return {
      verdict: 'FORMAT_ERROR',
      checks: [fail('json', '', 'INVALID_JSON', {}, location(raw, parsed.index))],
    }
  }
  const checks: Check[] = [pass('json', '')]
  const violation = validate(parsed.value, schema, '')
  if (violation) return { verdict: 'FORMAT_ERROR', checks: [...checks, violation] }
  checks.push(pass('schema', ''))
  for (const rule of assertions) checks.push(checkRule(parsed.value, rule))
  return {
    verdict: checks.every((check) => check.status === 'PASS') ? 'PASSED' : 'WRONG_ANSWER',
    checks,
  }
}

/** 纯文本题判题（outputMode: text）。不解析 JSON，原文按原样判定。 */
export function judgeText(raw: string, assertions: Assertion[]): JudgeResult {
  if (new TextEncoder().encode(raw).length > MAX_OUTPUT_BYTES) throw new OutputLimitError()
  const checks = assertions.map((rule) => checkText(raw, rule))
  return {
    verdict: checks.every((check) => check.status === 'PASS') ? 'PASSED' : 'WRONG_ANSWER',
    checks,
  }
}

function checkText(raw: string, rule: Assertion): Check {
  const id = rule.id
  switch (rule.op) {
    case 'sentenceCount': {
      // 按 。！？!? 与换行切分，去掉空段后计数。
      const count = raw.split(/[。！？!?\n]/u).filter((segment) => segment.trim() !== '').length
      return count === rule.equals
        ? pass(id, '')
        : fail(id, '', 'SENTENCE_COUNT', rule.equals ?? null, count)
    }
    case 'maxChars': {
      // 去掉所有空白后按 Unicode 码点计数，与前端字数显示一致。
      const count = [...raw.replace(/\s/gu, '')].length
      return count <= (rule.max ?? 0)
        ? pass(id, '')
        : fail(id, '', 'MAX_CHARS', rule.max ?? null, count)
    }
    case 'containsAll': {
      const fold = (text: string) => (rule.caseInsensitive ? text.toLowerCase() : text)
      const body = fold(raw)
      const missing = (rule.words ?? []).filter((word) => !body.includes(fold(word)))
      return missing.length === 0
        ? pass(id, '')
        : fail(id, '', 'MISSING_WORD', rule.words ?? [], missing)
    }
    case 'containsInOrder': {
      // 每个词都必须出现，且首次出现的位置严格递增（如“决定”必须在“待办”之前）。
      const fold = (text: string) => (rule.caseInsensitive ? text.toLowerCase() : text)
      const body = fold(raw)
      const words = rule.words ?? []
      let cursor = 0
      const missing: string[] = []
      for (const word of words) {
        const at = body.indexOf(fold(word), cursor)
        if (at < 0) missing.push(word)
        else cursor = at + fold(word).length
      }
      if (missing.length > 0) return fail(id, '', 'MISSING_WORD', words, missing)
      return pass(id, '')
    }
    case 'linePrefixesInOrder': {
      // 每个词都必须是某一行的行首（忽略行首空白），且所在行严格递增（如“决定：”行在“待办：”行之前）。
      const fold = (text: string) => (rule.caseInsensitive ? text.toLowerCase() : text)
      const lines = raw.split('\n').map((line) => fold(line.trimStart()))
      const words = rule.words ?? []
      let lastLine = -1
      const missing: string[] = []
      for (const word of words) {
        const at = lines.findIndex((line, index) => index > lastLine && line.startsWith(fold(word)))
        if (at < 0) missing.push(word)
        else lastLine = at
      }
      if (missing.length > 0) return fail(id, '', 'MISSING_WORD', words, missing)
      return pass(id, '')
    }
    case 'notContains': {
      // 任一禁用词出现即失败；列出实际出现的词。
      const fold = (text: string) => (rule.caseInsensitive ? text.toLowerCase() : text)
      const body = fold(raw)
      const found = (rule.words ?? []).filter((word) => body.includes(fold(word)))
      return found.length === 0
        ? pass(id, '')
        : fail(id, '', 'FORBIDDEN_WORD', [], found)
    }
    case 'uniqueLines': {
      // 非空行（去掉首尾空白）不得重复；没有任何非空行则判为空输出。
      const lines = raw.split('\n').map((line) => line.trim()).filter((line) => line !== '')
      if (lines.length === 0) return fail(id, '', 'EMPTY', 'at least one line', 0)
      const seen = new Set<string>()
      const duplicates = lines.filter((line) => {
        const repeated = seen.has(line)
        seen.add(line)
        return repeated
      })
      return duplicates.length === 0
        ? pass(id, '')
        : fail(id, '', 'DUPLICATE_LINE', 'unique', [...new Set(duplicates)])
    }
    default:
      throw new Error('unregistered judge operation')
  }
}

/** 失败的业务断言 id，按出现顺序。json 与 schema 的失败属于格式错误，不列入（与题包 fixtures 约定一致）。 */
export function failedCheckIds(result: JudgeResult): string[] {
  return result.checks
    .filter((check) => check.status === 'FAIL' && check.id !== 'json' && check.id !== 'schema')
    .map((check) => check.id)
}
