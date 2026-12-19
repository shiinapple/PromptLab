import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync, existsSync } from 'node:fs'
import { grade, batchScore } from '../src/judge/judge.ts'
import { parseOutputs } from '../src/practice/manualCommand.ts'

const root = new URL('../../content/problems/', import.meta.url)
const read = file => JSON.parse(readFileSync(new URL(file,root),'utf8'))
for (const [id,versions] of Object.entries(read('hashes.json'))) {
  for (const version of Object.keys(versions)) {
    const base = id+'/v'+version+'/'
    const problem = read(base+'problem.json')
    const schema = existsSync(new URL(base+'schema.json',root)) ? read(base+'schema.json') : undefined
    for (const key of problem.caseIds) {
      const {assertions} = read(base+'cases/'+key+'.json')
      const plan = {assertions,schema,outputMode:problem.outputMode ?? problem.output?.mode ?? 'json'}
      test(base+key+' published examples',()=>{
        for (const item of read(base+'fixtures/'+key+'.json')) {
          const result = grade(item.rawOutput,plan)
          assert.equal(result.verdict,item.verdict,item.id)
          const ids = result.checks.filter(c=>c.status==='FAIL' && !['json','schema'].includes(c.id)).map(c=>c.id)
          assert.deepEqual(ids.sort(),[...item.failedCheckIds].sort(),item.id)
          assert.equal(result.score===100,item.verdict==='PASSED',item.id)
        }
      })
    }
  }
}
test('scoring uses group shares, weights within a group, and no unfinished averages',()=>{
  const rules = ['format','content','constraints','accuracy'].flatMap((dimension,g)=>
    ['a','b'].map((expected,i)=>({dimension,op:'contains',id:g+'-'+i,expected:g===2 && i?'x':expected})))
  assert.equal(grade('ab',{assertions:rules,outputMode:'text'}).score,85)
  rules[5].weight=3
  assert.equal(grade('ab',{assertions:rules.slice(4,6),outputMode:'text'}).score,25)
  const items = [80,90,100].map(score=>({state:'done',score}))
  assert.equal(batchScore(items),90)
  for (const state of ['failed','pending','skipped','waiting']) assert.equal(batchScore([...items,{state}]),null)
  assert.equal(batchScore([]),null)
})
test('manual batch rejects extra IDs and blank results before submitting',()=>{
  const item = {runId:'one',rawOutput:'ok'}
  assert.throws(()=>parseOutputs(JSON.stringify([item,{...item,runId:'two'}]),['one']))
  assert.throws(()=>parseOutputs(JSON.stringify([{...item,rawOutput:' '}]),['one']))
})

function course(id, output) {
  const { assertions } = read(id + '/v2/cases/case-1.json')
  return grade(output, { assertions, outputMode: 'text' })
}

test('quotes must match the source, even in a second span', () => {
  assert.equal(course('013', '「收到商品后 7 日内」').score, 100)
  for (const output of ['「」', '「 」', '「收到商品后 8 日内」', '「退款」「虚构句」']) {
    assert.equal(course('013', output).verdict, 'WRONG_ANSWER')
  }
})

test('graduation vocabulary respects case, punctuation and the 120 character boundary', () => {
  assert.equal(course('016', 'CAT! '.repeat(30)).score, 100)
  for (const output of ['CAT! '.repeat(30) + '.', 'the sun rises', 'a 猫', '...']) {
    assert.equal(course('016', output).verdict, 'WRONG_ANSWER')
  }
})

test('each owner needs a separate task and every checklist item needs a verdict', () => {
  assert.equal(course('012', '王敏、李强整理表格').verdict, 'WRONG_ANSWER')
  assert.equal(course('012', '王敏负责整理周报并在周五之前交给店长审核\n李强确认采购').score, 100)
  assert.equal(course('014', '负责人：通过\n日期：通过\n数字：通过\n结论：').verdict, 'WRONG_ANSWER')
})
