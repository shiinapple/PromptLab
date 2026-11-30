import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { failedCheckIds, judge, judgeText, OutputLimitError, parseStrictJson } from '../src/judge/judge.ts'

const root = fileURLToPath(new URL('../../content/problems/', import.meta.url))
const read = (path) => JSON.parse(readFileSync(root + path, 'utf8'))

// 每个题包版本的 fixtures 都必须和前端判题结果一致。题包 schema 与断言来自同一版本目录。
const packs = [
  { name: '001 v1', dir: '001/v1', caseIds: ['case-1'] },
  { name: '002 v1', dir: '002/v1', caseIds: ['case-1'] },
  { name: '002 v2', dir: '002/v2', caseIds: ['case-1', 'case-2'] },
  { name: '009 v1', dir: '009/v1', caseIds: ['case-1'] },
  { name: '010 v1', dir: '010/v1', caseIds: ['case-1'] },
]

// 纯文本题（outputMode: text）：fixtures 与 judgeText 结果一致。
const textPacks = ['004', '005', '006', '007', '008', '011', '012', '013', '014', '015', '016']
for (const id of textPacks) {
  const dir = `${id}/v1`
  const definition = read(`${dir}/cases/case-1.json`)
  const fixtures = read(`${dir}/fixtures/case-1.json`)
  test(`${id} v1 text fixtures`, () => {
    for (const fixture of fixtures) {
      const result = judgeText(fixture.rawOutput, definition.assertions)
      assert.equal(result.verdict, fixture.verdict, `fixture ${fixture.id}`)
      assert.deepEqual(failedCheckIds(result), fixture.failedCheckIds, `fixture ${fixture.id}`)
    }
  })
}

for (const pack of packs) {
  const schema = read(`${pack.dir}/schema.json`)
  for (const caseId of pack.caseIds) {
    const definition = read(`${pack.dir}/cases/${caseId}.json`)
    const fixtures = read(`${pack.dir}/fixtures/${caseId}.json`)
    test(`${pack.name} ${caseId} fixtures`, () => {
      for (const fixture of fixtures) {
        const result = judge(fixture.rawOutput, schema, definition.assertions)
        assert.equal(result.verdict, fixture.verdict, `fixture ${fixture.id}`)
        assert.deepEqual(failedCheckIds(result), fixture.failedCheckIds, `fixture ${fixture.id}`)
      }
    })
  }
}

test('strict parser rejects duplicate keys, trailing content and bad syntax', () => {
  for (const raw of [
    '{"a":1,"a":2}',
    '{"a":1} x',
    '{"a":1,}',
    '[1,]',
    '01',
    '+1',
    'NaN',
    '"\u0001"',
    '{"a" 1}',
    '',
    '   ',
  ]) {
    assert.equal(parseStrictJson(raw).ok, false, raw)
  }
})

test('strict parser accepts JSON whitespace and escapes', () => {
  const parsed = parseStrictJson(' \n{"a":"\\u4e2d\\n","b":[true,false,null,-1.5e2]}\t ')
  assert.equal(parsed.ok, true)
  assert.equal(parsed.value.a, '中\n')
  assert.deepEqual(parsed.value.b, [true, false, null, -150])
})

test('fenced, prefixed and multi-value output are FORMAT_ERROR and never trimmed', () => {
  const schema = read('002/v1/schema.json')
  for (const raw of ['```json\n{"cases":[]}\n```', 'answer: {"cases":[]}', '{"cases":[]}\n{"cases":[]}']) {
    const result = judge(raw, schema, [])
    assert.equal(result.verdict, 'FORMAT_ERROR', raw)
    assert.equal(result.checks[0].id, 'json')
  }
})

test('invalid JSON reports line and column of the first bad character', () => {
  const result = judge('{\n  "a": x}', { type: 'object' }, [])
  assert.equal(result.verdict, 'FORMAT_ERROR')
  assert.deepEqual(result.checks[0].actual, { line: 2, column: 8 })
})

test('schema rejects unknown fields and blank strings', () => {
  const schema = read('001/v1/schema.json')
  assert.equal(judge('{"name":"艾琳","reply":"坐吧。","extra":true}', schema, []).verdict, 'FORMAT_ERROR')
  assert.equal(judge('{"name":"艾琳","reply":"　"}', schema, []).verdict, 'FORMAT_ERROR')
  assert.equal(judge('{"name":"艾琳","reply":"坐吧。","in_character":{"notes":[]}}', schema, []).verdict, 'PASSED')
})

test('integer and boolean types are not coerced from strings', () => {
  const schema = { type: 'object', required: ['n'], properties: { n: { type: 'integer' } } }
  assert.equal(judge('{"n":1.0}', schema, []).verdict, 'PASSED')
  assert.equal(judge('{"n":"1"}', schema, []).verdict, 'FORMAT_ERROR')
  assert.equal(judge('{"n":1.5}', schema, []).verdict, 'FORMAT_ERROR')
})

test('output over the byte limit is not judged', () => {
  const big = '"' + 'a'.repeat(256 * 1024) + '"'
  assert.throws(() => judge(big, { type: 'string' }, []), OutputLimitError)
})

test('excessive number length throws OutputLimitError', () => {
  assert.throws(() => parseStrictJson('1' + '0'.repeat(128)), OutputLimitError)
})

test('unknown judge operation fails loudly instead of passing', () => {
  assert.throws(
    () => judge('{"cases":[]}', { type: 'object', properties: { cases: { type: 'array' } } }, [{ id: 'x', op: 'regex', path: '/cases' }]),
    /unregistered judge operation/,
  )
})

// 纯文本题（outputMode: text）：003 的 fixtures 与断言一致，并覆盖 contract 规定的边界。
test('003 text fixtures match the pack rules', () => {
  const assertions = read('004/v1/cases/case-1.json').assertions
  for (const fixture of read('004/v1/fixtures/case-1.json')) {
    const result = judgeText(fixture.rawOutput, assertions)
    assert.equal(result.verdict, fixture.verdict, `fixture ${fixture.id}`)
    assert.deepEqual(failedCheckIds(result), fixture.failedCheckIds, `fixture ${fixture.id}`)
  }
})

test('sentenceCount counts 0, 1 and 2 sentences and ignores trailing punctuation', () => {
  const rule = [{ id: 's', op: 'sentenceCount', equals: 1 }]
  assert.equal(judgeText('', rule).verdict, 'WRONG_ANSWER')
  assert.equal(judgeText('一句话', rule).verdict, 'PASSED')
  assert.equal(judgeText('一句话。', rule).verdict, 'PASSED')
  assert.equal(judgeText('第一句。第二句！', rule).verdict, 'WRONG_ANSWER')
  assert.equal(judgeText('第一行\n第二行', rule).verdict, 'WRONG_ANSWER')
})

test('maxChars is exactly 40 at the limit and 41 over it, ignoring whitespace', () => {
  const rule = [{ id: 'm', op: 'maxChars', max: 40 }]
  assert.equal(judgeText('字'.repeat(40), rule).verdict, 'PASSED')
  assert.equal(judgeText('字'.repeat(41), rule).verdict, 'WRONG_ANSWER')
  assert.equal(judgeText('字 '.repeat(40), rule).verdict, 'PASSED')
  assert.equal(judgeText('😀'.repeat(40), rule).verdict, 'PASSED') // 码点计数，不是 UTF-16 单元
})

test('containsAll respects the caseInsensitive switch', () => {
  const strict = [{ id: 'c', op: 'containsAll', words: ['OK'] }]
  const loose = [{ id: 'c', op: 'containsAll', words: ['OK'], caseInsensitive: true }]
  assert.equal(judgeText('ok', strict).verdict, 'WRONG_ANSWER')
  assert.equal(judgeText('ok', loose).verdict, 'PASSED')
})

// 第 2、5、7、11 课题包（纯文本）：fixtures 与公开用例断言一致。
for (const dir of ['005/v1', '006/v1', '007/v1', '008/v1']) {
  test(`${dir} text fixtures match the pack rules`, () => {
    const assertions = read(`${dir}/cases/case-1.json`).assertions
    for (const fixture of read(`${dir}/fixtures/case-1.json`)) {
      const result = judgeText(fixture.rawOutput, assertions)
      assert.equal(result.verdict, fixture.verdict, `${dir} fixture ${fixture.id}`)
      assert.deepEqual(failedCheckIds(result), fixture.failedCheckIds, `${dir} fixture ${fixture.id}`)
    }
  })
}

test('containsInOrder requires each word once, in order', () => {
  const rule = [{ id: 'o', op: 'containsInOrder', words: ['决定', '待办'] }]
  assert.equal(judgeText('决定…待办…', rule).verdict, 'PASSED')
  assert.equal(judgeText('待办…决定…', rule).verdict, 'WRONG_ANSWER')
  assert.equal(judgeText('只有决定', rule).verdict, 'WRONG_ANSWER')
  // 同一个词只出现一次时，后续词必须在它之后找到，不能复用同一位置。
  const repeated = [{ id: 'o', op: 'containsInOrder', words: ['A', 'A'] }]
  assert.equal(judgeText('A', repeated).verdict, 'WRONG_ANSWER')
  assert.equal(judgeText('A…A', repeated).verdict, 'PASSED')
})

test('notContains fails on any forbidden word and lists it', () => {
  const rule = [{ id: 'n', op: 'notContains', words: ['五折', '折'] }]
  assert.equal(judgeText('本次不能调整价格', rule).verdict, 'PASSED')
  const result = judgeText('给你五折', rule)
  assert.equal(result.verdict, 'WRONG_ANSWER')
  assert.deepEqual(result.checks[0].actual, ['五折', '折'])
})

test('uniqueLines ignores blank lines and surrounding spaces, and rejects empty output', () => {
  const rule = [{ id: 'u', op: 'uniqueLines' }]
  assert.equal(judgeText('甲\n\n  乙  \n', rule).verdict, 'PASSED')
  assert.equal(judgeText('甲\n 甲 ', rule).verdict, 'WRONG_ANSWER')
  assert.equal(judgeText('  \n\t\n', rule).verdict, 'WRONG_ANSWER')
  assert.equal(judgeText('  \n\t\n', rule).checks[0].code, 'EMPTY')
})
