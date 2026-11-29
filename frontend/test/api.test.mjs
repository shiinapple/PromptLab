import assert from 'node:assert/strict'
import { test } from 'node:test'
import { parseBody } from '../src/practice/body.ts'

test('empty body (e.g. 201 register) parses to undefined', () => {
  assert.equal(parseBody(''), undefined)
})
test('JSON body is parsed', () => {
  assert.deepEqual(parseBody('{"userId":"u1"}'), { userId: 'u1' })
})
