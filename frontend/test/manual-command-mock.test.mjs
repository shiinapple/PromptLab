import assert from 'node:assert/strict'
import { execFile } from 'node:child_process'
import { once } from 'node:events'
import { mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises'
import { createServer } from 'node:http'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { test } from 'node:test'
import { promisify } from 'node:util'
import { runCommand } from '../src/practice/manualCommand.ts'

const execute = promisify(execFile)
const rawOutput = ' 本地 Mock 原文\n'
const requests = ['first-run', 'second-run'].map((runId, index) => ({
  caseId: `case-${index + 1}`,
  runId,
  request: { model: 'YOUR_MODEL', messages: [{ role: 'user', content: `input "${index}" $HOME` }], stream: false },
}))

async function withMock(t, finishReasonFor, verify) {
  const home = await mkdtemp(join(tmpdir(), 'promptlab-d0-command-'))
  t.after(() => rm(home, { recursive: true, force: true }))
  const received = []
  const server = createServer(async (req, res) => {
    const chunks = []
    for await (const chunk of req) chunks.push(chunk)
    received.push({
      method: req.method,
      path: req.url,
      authorization: req.headers['authorization'],
      body: JSON.parse(Buffer.concat(chunks).toString('utf8')),
    })
    res.setHeader('Content-Type', 'application/json')
    res.end(JSON.stringify({
      choices: [{ finish_reason: finishReasonFor(received.length), message: { role: 'assistant', content: rawOutput } }],
    }))
  })
  server.listen(0, '127.0.0.1')
  await once(server, 'listening')
  t.after(() => new Promise((resolve, reject) => server.close(error => error ? reject(error) : resolve())))

  const config = join(home, '.config', 'promptlab')
  await mkdir(config, { recursive: true })
  await writeFile(join(config, 'env'), [
    'export PROMPTLAB_KEY=test-key',
    'export PROMPTLAB_MODEL=mock-model',
    `export PROMPTLAB_BASE_URL=http://127.0.0.1:${server.address().port}/v1/chat/completions`,
  ].join('\n'), { mode: 0o600 })
  const script = join(home, 'run.sh')
  await writeFile(script, runCommand(requests))
  await verify(() => execute('bash', [script], {
    cwd: home,
    env: { HOME: home, TMPDIR: home, PATH: process.env.PATH },
    timeout: 10_000,
  }), received)
}

test('D0 shell command sends both requests in order and prints the raw output array', async t => {
  await withMock(t, () => 'stop', async (run, received) => {
    // execFile resolves only when the command exits with code 0.
    const { stdout, stderr } = await run()
    assert.equal(stderr, '')
    assert.deepEqual(JSON.parse(stdout), requests.map(({ runId }) => ({ runId, rawOutput })))
    assert.deepEqual(received, requests.map(({ request }) => ({
      method: 'POST',
      path: '/v1/chat/completions',
      authorization: 'Bearer test-key',
      body: { ...request, model: 'mock-model' },
    })))
  })
})

test('D0 shell command exits nonzero and names the truncated run', async t => {
  await withMock(t, index => index === 2 ? 'length' : 'stop', async (run, received) => {
    const { code, stderr, stdout } = await run().then(
      result => ({ ...result, code: 0 }),
      error => {
        if (!Number.isInteger(error.code)) throw error
        return error
      },
    )
    assert.match(stderr, /second-run.*length/)
    assert.equal(stdout, '')
    assert.equal(received.length, 2)
    assert.notEqual(code, 0, `shell returned success after Python reported: ${stderr.trim()}`)
  })
})
