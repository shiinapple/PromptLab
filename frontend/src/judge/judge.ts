/** 只读题包，按固定规则检查模型原文。正则检查在可终止的 Worker 内执行。 */
export type Verdict = 'PASSED' | 'FORMAT_ERROR' | 'WRONG_ANSWER'

export interface Check {
  id: string
  path: string
  dimension?: Dimension
  status: 'PASS' | 'FAIL' | 'WARN'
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
  enum?: Json[]
  minLength?: number
  maxLength?: number
  minItems?: number
  maxItems?: number
  additionalProperties?: boolean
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
  weight?: number
  dimension?: Dimension
  normalize?: string[]
  pattern?: string
  unit?: string
  min?: number
  rule?: Assertion
  /** text 题参数：sentenceCount 的段数、maxChars 的上限。 */
  equals?: number
  max?: number
  /** text 题参数：containsAll 的词表与大小写开关。 */
  words?: string[]
  caseInsensitive?: boolean
}

export type OutputMode = 'json' | 'text' | 'json-lenient'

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
    const n = Number(match[0])
    if (!Number.isFinite(n)) return bad()
    return n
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
    case 'number': return typeof value === 'number' && Number.isFinite(value)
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
  if (schema.enum && !schema.enum.includes(value)) return fail('schema', path, 'ENUM', schema.enum, value)
  if (Array.isArray(value) || typeof value === 'string') {
    const size = typeof value === 'string' ? [...value].length : value.length
    const min = schema.minLength ?? schema.minItems
    const max = schema.maxLength ?? schema.maxItems
    if (size < (min ?? 0) || size > (max ?? Infinity))
      return fail('schema', path, Array.isArray(value) ? 'ITEMS' : 'LENGTH', { min, max }, size)
  }
  if (typeof value === 'string' && schema.pattern !== undefined && !new RegExp(schema.pattern, 'u').test(value)) {
    return fail('schema', path, schema.pattern === '\\S' ? 'BLANK' : 'PATTERN', schema.pattern, {})
  }
  if (isObject(value)) {
    const properties = schema.properties ?? {}
    const required = new Set(schema.required ?? [])
    for (const key of Object.keys(properties)) {
      if (!Object.hasOwn(value, key)) {
        if (required.has(key)) return fail('schema', `${path}/${key}`, 'REQUIRED', key, {})
        continue
      }
      const child = validate(value[key], properties[key], `${path}/${key}`)
      if (child) return child
    }
    if (schema.additionalProperties !== true && Object.keys(value).some((key) => !Object.hasOwn(properties, key))) {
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
    } else if (isObject(current) && Object.hasOwn(current, token)) {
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

function canonical(value: Json | undefined): string {
  if (Array.isArray(value)) return '[' + value.map(canonical).join(',') + ']'
  if (isObject(value)) return '{' + Object.keys(value).sort().map(k=>JSON.stringify(k)+':'+canonical(value[k])).join(',') + '}'
  return JSON.stringify(value) ?? 'undefined'
}

function arrayRule(value: Json, input: Assertion): Check {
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
      const seen = new Set<string>()
      let unique = true
      for (const row of rows) {
        const key = canonical(pointer(row, rule.key ?? ''))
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
  const actual = new Map<string, Json | undefined>()
  for (const row of rows) {
    const key = pointer(row, rule.key ?? '')
    actual.set(typeof key === 'string' ? key : canonical(key), pointer(row, rule.value ?? ''))
  }
  const expected: Record<string, unknown> = Object.create(null)
  const observed: Record<string, unknown> = Object.create(null)
  let extra = actual.size
  for (const [key, want] of Object.entries(rule.expected ?? {})) {
    const got = actual.get(key)
    if (actual.has(key)) extra--
    if (!same(got, want)) {
      expected[key] = want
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


const shares = { format: 20, content: 30, constraints: 30, accuracy: 20 }
export type Dimension = keyof typeof shares
export type Plan = { outputMode: OutputMode; schema?: SchemaNode; assertions: Assertion[] }

function dimension(rule: Assertion): Dimension {
  if (rule.dimension && Object.hasOwn(shares, rule.dimension)) return rule.dimension
  switch (rule.op) {
    case 'matches': case 'linePrefixesInOrder': case 'sentenceCount': case 'containsInOrder': return 'format'
    case 'contains': case 'containsAll': case 'arraySize': case 'each': case 'owners': case 'checklist': return 'content'
    case 'equals': case 'mapEquals': case 'oneOf': case 'setEquals': case 'quoteFrom': case 'answer': return 'accuracy'
    default: return 'constraints'
  }
}

function normalize(input: unknown, rule: Assertion): unknown {
  if (typeof input !== 'string') return input
  return (rule.normalize ?? []).reduce((s, step) => {
    if (step === 'lowercase') return s.toLowerCase()
    return step === 'trim' ? s.trim() : s.replace(/\s+/gu, ' ')
  }, input)
}

function same(a: unknown, b: unknown): boolean {
  if (a === b) return true
  if (!a || !b || typeof a !== 'object' || typeof b !== 'object' || Array.isArray(a) !== Array.isArray(b)) return false
  return Object.keys(a).length === Object.keys(b).length && Object.entries(a).every(([k,v]) =>
    Object.hasOwn(b,k) && same(v, (b as Record<string,unknown>)[k]))
}

function evaluate(root: Json, rule: Assertion): Check {
  const { id, path = '', expected, op } = rule
  const value = pointer(root, path)
  if (value === undefined) return fail(id, path, 'REQUIRED', path, {})
  const target = normalize(value, rule)
  const text = typeof target === 'string' ? target : ''
  const options = Array.isArray(expected) ? expected : [expected]
  const lines = text.split(/\r?\n/).map(s => s.trim()).filter(Boolean)
  const result = (ok: boolean, code: string, want = expected, actual: unknown = target) =>
    ok ? pass(id,path) : fail(id, path, code, want, actual)
  const bounds = { min: rule.min, max: rule.max, unit: rule.unit }
  const within = (n: number) => n >= (rule.min ?? -Infinity) && n <= (rule.max ?? Infinity)
  switch (op) {
    case 'arraySize': case 'uniqueBy': case 'mapEquals': return arrayRule(root,rule)
    case 'equals': return result(same(target, normalize(expected, rule)), 'NOT_EQUAL')
    case 'oneOf': return result(options.some(x => same(target,normalize(x,rule))), 'NOT_ONE_OF')
    case 'setEquals': {
      if (!Array.isArray(value)) return fail(id,path,'TYPE','array',typeName(value))
      const values = value.map(x => normalize(rule.key ? pointer(x,rule.key) : x,rule))
      const missing = options.map(x=>normalize(x,rule))
      const unexpected = []
      for (const actual of values) {
        const index = missing.findIndex(x=>same(x,actual))
        if (index < 0) unexpected.push(actual)
        else missing.splice(index,1)
      }
      return result(!missing.length && !unexpected.length,'SET_MISMATCH',{missing},{unexpected})
    }
    case 'each':
      if (!Array.isArray(value)) return fail(id,path,'TYPE','array',typeName(value))
      for (const [i,item] of value.entries()) {
        const checked = evaluate(item,rule.rule!)
        if (checked.status === 'FAIL') return { ...checked, id, path: path+'/'+i+checked.path }
      }
      return pass(id,path)
    case 'contains': case 'notContains': {
      if (rule.words) return checkText(text,rule)
      const missed = options.filter(x=>text.includes(String(normalize(x,rule))) !== (op === 'contains'))
      return result(!missed.length, op === 'contains' ? 'MISSING_TEXT' : 'FORBIDDEN_TEXT', missed, missed)
    }
    case 'length': {
      const n = rule.unit === 'items' ? (Array.isArray(value) ? value.length : -1)
        : rule.unit === 'lines' ? lines.length : rule.unit === 'words' ? text.trim().split(/\s+/u).filter(Boolean).length : [...text].length
      return result(n >= 0 && within(n),'LENGTH',bounds,n)
    }
    case 'numberRange': return result(typeof value === 'number' && within(value),'RANGE',bounds)
    case 'matches': return result(typeof target === 'string' && new RegExp('^(?:'+rule.pattern+')$','u').test(text),'PATTERN',rule.pattern,{})
    case 'answer': {
      const matches = [...text.matchAll(/<answer>([^<>]*)<\/answer>/gu)]
      return result(matches.length === 1 && text.split('<answer>').length === 2 && text.split('</answer>').length === 2 &&
        matches[0][1].trim() === expected, 'NOT_EQUAL',expected,matches[0]?.[1].trim() ?? '')
    }
    case 'owners': {
      const owners = rule.words ?? []
      return result(lines.length === owners.length && owners.every(owner=>lines.filter(line=>line.includes(owner)).length===1)
        && lines.every(line=>owners.filter(owner=>line.includes(owner)).length===1 &&
          line.replace(owners.find(owner=>line.includes(owner)) ?? '', '').match(/\p{L}/u)), 'OWNERS',owners,{})
    }
    case 'quoteFrom': {
      const quotes = [...text.matchAll(/「([^「」]+)」/gu)]
      return result(quotes.length > 0 && quotes.length * 2 === (text.match(/[「」]/gu)?.length ?? 0)
        && quotes.every(m=>m[1].trim() && String(expected).includes(m[1])), 'QUOTE',{}, {})
    }
    case 'checklist': {
      const names = rule.words ?? []
      const items = lines.slice(-names.length)
      return result(names.every(n=>items.some(line=>line.replace(/^[\d.\s、)）-]+/u,'').split(/[：:]/u)[0].trim()===n))
        && items.every(line=>/[：:]\s*(未)?通过[。.]?$/u.test(line)) &&
        !/[：:]\s*(未)?通过[。.]?$/u.test(lines.at(-names.length-1) ?? ''),'CHECKLIST',names,{})
    }
    case 'audience': {
      const [staff,customer,...extra] = text.split('顾客版：')
      return result(!extra.length && !!staff.split('店员版：')[1]?.trim() && !!customer?.trim() &&
        !rule.words?.some(term=>customer.includes(term)), 'AUDIENCE',rule.words,{})
    }
    case 'allowedWords': {
      const allowed = new Set(rule.words)
      const words = text.toLowerCase().match(/[a-z]+|[^a-z\s.,!?;:"'()\-]/gu) ?? []
      const bad = words.find(w=>!allowed.has(w))
      return result(words.length > 0 && !bad, 'WORD_LIST', {}, bad ?? '')
    }
    default: return checkText(text,rule)
  }
}

/** 每一项只在所属维度内分配权重。缺少的维度不进入分母。 */
export function grade(raw: string, plan: Plan): JudgeResult & {score:number} {
  if (new TextEncoder().encode(raw).length > MAX_OUTPUT_BYTES) throw new OutputLimitError()
  let value: Json = raw
  const checks: Check[] = []
  if (plan.outputMode !== 'text') {
    const fence = plan.outputMode === 'json-lenient' && raw.match(/^\s*```(?:json)?[ \t]*\r?\n([\s\S]*?)\r?\n```\s*$/iu)
    if (fence) checks.push({ ...pass('format',''), status:'WARN', code:'FENCE_STRIPPED' })
    const parsed = parseStrictJson(fence ? fence[1] : raw)
    if (!parsed.ok) return {verdict:'FORMAT_ERROR',score:0,checks:[...checks,fail('json','','INVALID_JSON',{},location(raw,parsed.index))]}
    value = parsed.value
    checks.push({...pass('json',''),dimension:'format'})
  }
  if (plan.schema) {
    const violation = validate(value,plan.schema,'')
    if (violation) return {verdict:'FORMAT_ERROR',score:0,checks:[...checks,violation]}
    checks.push({...pass('schema',''),dimension:'format'})
  }
  const weights = new Map<string,number>()
  for (const rule of plan.assertions) {
    const check = evaluate(value,rule)
    // Bound feedback independently of the unmodified model output.
    for (const key of ['actual','expected'] as const)
      if ((JSON.stringify(check[key]) ?? '').length > 2048) {
        check[key] = check.code === 'BOUNDARY_MAPPING' ? { boundaries:{}, unexpectedCount:0 } : '…'
      }
    checks.push({...check,dimension:dimension(rule)})
    weights.set(rule.id,rule.weight ?? 1)
  }
  let points = 0, total = 0
  for (const [group,share] of Object.entries(shares)) {
    let passed = 0, available = 0
    for (const check of checks) {
      if (check.dimension !== group) continue
      const weight = weights.get(check.id) ?? 1
      available += weight
      if (check.status === 'PASS') passed += weight
    }
    if (available) { points += share * passed / available; total += share }
  }
  const ok = checks.every(check=>check.status !== 'FAIL')
  return {verdict:ok?'PASSED':'WRONG_ANSWER',checks,score:ok ? 100 : Math.min(99,Math.round(points * 100 / total))}
}

export function batchScore(items: {state:string;score?:number}[]) {
  if (!items.length || items.some(i=>i.state !== 'done' || typeof i.score !== 'number')) return null
  return Math.round(items.reduce((n,i)=>n+i.score!,0)/items.length)
}
