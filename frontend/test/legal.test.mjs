import assert from 'node:assert/strict'
import { test } from 'node:test'
import { LEGAL_DOCUMENTS, legalKindFromHash } from '../src/legal/legal.ts'

test('legal pages open only from #privacy and #terms', () => {
  assert.equal(legalKindFromHash('#privacy'), 'privacy')
  assert.equal(legalKindFromHash('#/terms'), 'terms')
  for (const hash of ['', '#', '#run-1', '#privacy-x']) assert.equal(legalKindFromHash(hash), undefined)
})

test('every legal paragraph has both languages', () => {
  for (const doc of Object.values(LEGAL_DOCUMENTS)) {
    for (const section of doc.sections) {
      for (const pair of [doc.title, section.heading, ...section.paragraphs]) {
        assert.equal(pair.length, 2)
        assert.ok(pair[0].trim() && pair[1].trim())
      }
    }
  }
})
