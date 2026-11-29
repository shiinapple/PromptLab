import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { test } from 'node:test'
import { parseOutputs, runCommand, SETUP_COMMAND } from '../src/practice/manualCommand.ts'

const requests = [
  { caseId: 'case-1', runId: 'run-1', request: { model: 'YOUR_MODEL', messages: [{ role: 'user', content: 'hi "$HOME" `x`' }], stream: false } },
  { caseId: 'case-2', runId: 'run-2', request: { model: 'YOUR_MODEL', messages: [{ role: 'user', content: 'two' }], stream: false } },
]

test('run command embeds requests through a quoted heredoc and never contains a key', () => {
  const text = runCommand(requests)
  assert.match(text, /<<'PROMPTLAB_REQUESTS_EOF'/)
  assert.match(text, /source ~\/\.config\/promptlab\/env/)
  // JSON 转义后引号变为 \"，但 $ 与反引号原样保留，quoted heredoc 不会展开它们。
  assert.ok(text.includes('hi \\"$HOME\\" `x`'))
  assert.doesNotMatch(text, /sk-|Bearer [A-Za-z0-9]/)
})

test('run command python runner is valid Python', () => {
  const text = runCommand(requests)
  const start = text.indexOf("<<'PROMPTLAB_PY_EOF'\n") + "<<'PROMPTLAB_PY_EOF'\n".length
  const end = text.indexOf('\nPROMPTLAB_PY_EOF', start)
  const script = text.slice(start, end)
  const check = spawnSync('python3', ['-c', 'import ast,sys; ast.parse(sys.stdin.read())'], { input: script })
  if (check.error) return // python3 not installed on this machine
  assert.equal(check.status, 0, String(check.stderr))
})

test('setup command stores the key with restricted permissions and never receives it as an argument', () => {
  assert.match(SETUP_COMMAND, /chmod 600 ~\/\.config\/promptlab\/env/)
  assert.match(SETUP_COMMAND, /read -rs "k\?/)
  assert.doesNotMatch(SETUP_COMMAND, /sk-/)
})

test('parseOutputs maps each runId to its raw output', () => {
  const text = JSON.stringify([{ runId: 'run-1', rawOutput: 'a\nb' }, { runId: 'run-2', rawOutput: '{}' }])
  const outputs = parseOutputs(text, ['run-1', 'run-2'])
  assert.equal(outputs.get('run-1'), 'a\nb')
  assert.equal(outputs.get('run-2'), '{}')
})

test('parseOutputs rejects invalid JSON, non-arrays, missing and duplicate runs', () => {
  assert.throws(() => parseOutputs('not json', ['run-1']), /不是有效的 JSON|not valid JSON/)
  assert.throws(() => parseOutputs('{}', ['run-1']), /数组|array/)
  assert.throws(() => parseOutputs(JSON.stringify([{ runId: 'run-1' }]), ['run-1']), /rawOutput/)
  assert.throws(() => parseOutputs(JSON.stringify([{ runId: 'run-1', rawOutput: 'x' }]), ['run-1', 'run-2']), /缺少 1|Missing outputs for 1/)
  assert.throws(() => parseOutputs(JSON.stringify([
    { runId: 'run-1', rawOutput: 'x' }, { runId: 'run-1', rawOutput: 'y' },
  ]), ['run-1']), /两次|more than once/)
})
