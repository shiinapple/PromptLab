import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { test } from 'node:test'
import { apiErrorMessage, apiErrorText } from '../src/i18n/errors.ts'
import { setLocale, t } from '../src/i18n/locale.ts'
import { describeFailure, checkLabel, statusTitle } from '../src/practice/labels.ts'

const api = await readFile(new URL('../../docs/design/API.md', import.meta.url), 'utf8')
// 只取 4xx/5xx 错误表中的业务码；run 状态名（如 EXPIRED）出现在说明里，不属于错误码。
const RUN_STATES = new Set(['EXPIRED', 'PENDING', 'COMPLETED', 'FAILED', 'CANCELED', 'PATCH'])
const documentedCodes = [...new Set(api.split('\n')
  .filter(line => /^\| (4\d\d|5\d\d) \|/.test(line))
  .flatMap(line => line.match(/\b[A-Z][A-Z0-9_]{2,}\b/g) ?? [])
  .filter(code => !RUN_STATES.has(code)))]

test('every business code in the API.md error table has zh-CN and en text', () => {
  assert.ok(documentedCodes.length >= 20, `parsed only ${documentedCodes.length} codes`)
  for (const code of documentedCodes) {
    const text = apiErrorText[code]
    assert.ok(text, `missing ${code}`)
    assert.ok(text['zh-CN'].trim(), `empty zh-CN for ${code}`)
    assert.ok(text.en.trim(), `empty en for ${code}`)
  }
})

test('non-JSON Nginx responses fall back by status in both languages', () => {
  for (const locale of ['zh-CN', 'en']) {
    setLocale(locale, { persist: false })
    for (const status of [413, 502, 503]) {
      const message = apiErrorMessage(undefined, status)
      assert.ok(message.length > 0)
      assert.ok(!message.includes(String(status)) || status === 502 || status === 503 || status === 413, message)
    }
    assert.match(apiErrorMessage(undefined, 418), locale === 'en' ? /HTTP 418/ : /HTTP 418/)
  }
  setLocale('zh-CN', { persist: false })
})

test('error text switches with the current locale', () => {
  setLocale('en', { persist: false })
  assert.equal(apiErrorMessage('INVALID_LOCALE', 400), apiErrorText.INVALID_LOCALE.en)
  setLocale('zh-CN', { persist: false })
  assert.equal(apiErrorMessage('INVALID_LOCALE', 400), apiErrorText.INVALID_LOCALE['zh-CN'])
})

test('rule and status labels are bilingual and reactive', () => {
  const check = { id: 'json', path: '', status: 'FAIL', code: 'BLANK', expected: null, actual: null }
  setLocale('zh-CN', { persist: false })
  assert.equal(checkLabel(check), 'JSON 语法')
  assert.equal(statusTitle('WRONG_ANSWER'), '答案错误')
  assert.equal(describeFailure({ ...check, path: 'a' }), 'a 不能为空白。')
  setLocale('en', { persist: false })
  assert.equal(checkLabel(check), 'JSON syntax')
  assert.equal(statusTitle('WRONG_ANSWER'), 'Wrong answer')
  assert.equal(describeFailure({ ...check, path: 'a' }), 'a must not be blank.')
  setLocale('zh-CN', { persist: false })
})

test('business check names come from the problem data, not the frontend', () => {
  const check = { id: 'case-count', path: '/cases', status: 'FAIL', code: 'ARRAY_SIZE', expected: 6, actual: 5 }
  assert.equal(checkLabel(check, [{ id: 'case-count', label: 'Item count of /cases' }]), 'Item count of /cases')
  assert.equal(checkLabel(check), 'case-count')
  setLocale('zh-CN', { persist: false })
  const mapping = { id: 'm', path: '/cases', status: 'FAIL', code: 'BOUNDARY_MAPPING',
    expected: { boundaries: { 5: false, 13: false } },
    actual: { boundaries: { 5: true, 13: null }, unexpectedCount: 1 } }
  assert.equal(describeFailure(mapping), '5 应为 false，实际为 true。缺少 13。另有 1 个题目未要求的项。')
  assert.equal(describeFailure({ ...check, code: 'DUPLICATE_KEY', expected: 6, actual: 5 }),
    '有重复的键：6 项中只有 5 个不同的值。')
})

test('judge v2 failure codes have generic descriptions', () => {
  setLocale('zh-CN', { persist: false })
  const base = { id: 'x', path: '/label', status: 'FAIL', expected: null, actual: null }
  assert.equal(describeFailure({ ...base, code: 'NOT_EQUAL', expected: 'bug', actual: 'feature' }),
    '/label 应为 "bug"，实际为 "feature"。')
  assert.equal(describeFailure({ ...base, code: 'NOT_EQUAL', expected: 'bug', actual: {} }), '/label 应为 "bug"，实际为 （缺失）。')
  assert.equal(describeFailure({ ...base, code: 'SET_MISMATCH', expected: { missing: ['a'] }, actual: { unexpected: ['c'] } }),
    '缺少 "a"；多出 "c"。')
  assert.equal(describeFailure({ ...base, path: '', code: 'LENGTH', expected: { unit: 'words', max: 3 }, actual: 5 }),
    '正文 为 5 词，要求至多 3。')
  assert.equal(describeFailure({ ...base, code: 'MISSING_TEXT', expected: ['月港'] }), '缺少内容："月港"。')
  setLocale('en', { persist: false })
  assert.equal(describeFailure({ ...base, code: 'RANGE', expected: { min: 0, max: 10 }, actual: 12 }),
    '/label is 12; expected 0 to 10.')
  assert.equal(checkLabel({ ...base, id: 'format', status: 'WARN', code: 'FENCE_STRIPPED' }), 'Output format')
  setLocale('zh-CN', { persist: false })
})

test('t() returns the text for the active locale only', () => {
  setLocale('zh-CN', { persist: false })
  assert.equal(t('中', 'EN'), '中')
  setLocale('en', { persist: false })
  assert.equal(t('中', 'EN'), 'EN')
  setLocale('zh-CN', { persist: false })
})
