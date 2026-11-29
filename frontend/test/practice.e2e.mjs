import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { mkdtemp, readFile, rm } from 'node:fs/promises'
import { createServer } from 'node:net'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { once } from 'node:events'
import { setTimeout as sleep } from 'node:timers/promises'
import { randomUUID } from 'node:crypto'
import { allOutputs, copyManualRequests, manualOutputs } from './manual-e2e.mjs'
import { modelMock } from './model-mock.mjs'

const root = fileURLToPath(new URL('../../', import.meta.url))
const temp = await mkdtemp(join(tmpdir(), 'promptlab-m2-e2e-'))
const children = []
const mocks = []
let socket

function start(command, args, options = {}) {
  const child = spawn(command, args, { ...options, stdio: ['ignore', 'pipe', 'pipe'] })
  const entry = { child, command, log: '' }
  children.push(entry)
  child.on('error', err => { entry.log += err.message })
  for (const stream of [child.stdout, child.stderr]) {
    stream.on('data', data => { entry.log = (entry.log + data).slice(-12_000) })
  }
  return child
}

async function until(check, label, attempts = 100) {
  for (let i = 0; i < attempts; i++) {
    try {
      const value = await check()
      if (value) return value
    } catch (err) {
      if (!(err instanceof TypeError && err.message === 'fetch failed')) throw err
    }
    await sleep(100)
  }
  throw new Error(`Timed out: ${label}`)
}

async function freePort() {
  const listener = createServer().listen(0, '127.0.0.1')
  await once(listener, 'listening')
  const { port } = listener.address()
  await new Promise((resolve, reject) => listener.close(err => err ? reject(err) : resolve()))
  return port
}

try {
  const apiPort = await freePort()
  const api = `http://127.0.0.1:${apiPort}`
  const database = join(temp, 'practice.sqlite3')
  function startBackend(jar) {
    return start('java', ['-jar', jar, '--spring.profiles.active=local-practice', `--server.port=${apiPort}`,
      `--prompt-practice.database.path=${database}`], { cwd: temp })
  }
  const waitForBackend = () => until(async () => (await fetch(`${api}/api/health`)).ok, 'Spring readiness')
  async function createV1Run(intent, key) {
    const { token } = await (await fetch(`${api}/api/practice/session`)).json()
    return fetch(`${api}/api/runs`, {
      method: 'POST', headers: { 'Content-Type': 'application/json', 'X-Practice-CSRF': token, 'Idempotency-Key': key },
      body: JSON.stringify(intent),
    })
  }

  let previousRun
  const v1Jar = process.env.PROMPTLAB_V1_JAR
  if (v1Jar) {
    const previous = startBackend(resolve(v1Jar))
    await waitForBackend()
    const { version } = await (await fetch(`${api}/api/problems/002`)).json()
    assert.equal(version, 1)
    const body = { problemId: '002', version: 1, caseId: 'case-1', mode: 'D0',
      slots: { user: '升级前草稿 {{requirement}}' } }
    const key = randomUUID()
    const response = await createV1Run(body, key)
    assert.equal(response.status, 201)
    previousRun = { key, body, run: await response.json() }
    const stopped = once(previous, 'exit')
    previous.kill()
    await stopped
  }

  startBackend(join(root, 'backend/target/prompt-practice-0.1.0-SNAPSHOT.jar'))
  await waitForBackend()
  if (previousRun) {
    const replay = await createV1Run(previousRun.body, previousRun.key)
    assert.equal(replay.status, 200)
    assert.deepEqual(await replay.json(), previousRun.run)
    assert.equal((await createV1Run(previousRun.body, randomUUID())).status, 409)
  }
  const webPort = await freePort()
  const origin = `http://127.0.0.1:${webPort}`
  const frontend = join(root, 'frontend')
  const snippet = await readFile(join(root, 'deploy/nginx/csp.conf'), 'utf8')
  const policy = snippet.match(/add_header Content-Security-Policy "([^"]+)" always;/)[1]
  function startPreview(port, csp) {
    start(process.execPath, ['--input-type=module', '-e',
      'import { preview } from "vite"; await preview({ preview: { port: Number(process.env.TEST_PORT), strictPort: true, headers: { "Content-Security-Policy": process.env.TEST_CSP } } });'],
    { cwd: frontend, env: {
      ...process.env, PROMPT_PRACTICE_API_PORT: String(apiPort), TEST_CSP: csp, TEST_PORT: String(port),
    } })
  }
  startPreview(webPort, policy)
  await until(async () => (await fetch(`${origin}/api/problems/002`)).ok, 'built Vite preview and proxy')
  assert.equal((await fetch(origin)).headers.get('content-security-policy'), policy)

  const chrome = process.env.CHROME_BIN ?? (process.platform === 'darwin'
    ? '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome' : 'google-chrome')
  const cdpPort = await freePort()
  start(chrome, ['--headless', '--disable-background-networking', '--no-first-run',
    `--remote-debugging-port=${cdpPort}`, `--user-data-dir=${join(temp, 'chrome')}`, 'about:blank'])
  async function chromeJson(path, options) {
    return (await fetch(`http://127.0.0.1:${cdpPort}${path}`, options)).json()
  }
  const tab = await until(async () => (await chromeJson('/json/list'))
    .find(page => page.type === 'page'), 'Chrome devtools')
  socket = new WebSocket(tab.webSocketDebuggerUrl)
  await once(socket, 'open')

  let sequence = 0
  async function send(method, params = {}) {
    const id = ++sequence
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        socket.removeEventListener('message', receive)
        reject(new Error(`DevTools timeout: ${method}`))
      }, 10_000)
      function receive({ data }) {
        const message = JSON.parse(data)
        if (message.id !== id) return
        clearTimeout(timer)
        socket.removeEventListener('message', receive)
        if (message.error) reject(new Error(JSON.stringify(message.error)))
        else resolve(message.result)
      }
      socket.addEventListener('message', receive)
      socket.send(JSON.stringify({ id, method, params }))
    })
  }
  async function page(expression) {
    const response = await send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true })
    if (response.exceptionDetails) throw new Error(response.exceptionDetails.exception?.description ?? 'Chrome evaluation error')
    return response.result.value
  }
  async function waitFor(expression, label) {
    return until(() => page(expression), label)
  }
  async function change(id, value) {
    await page(`(() => { const node = document.querySelector(${JSON.stringify(id)});
      node.value = ${JSON.stringify(value)}; node.dispatchEvent(new Event('input', { bubbles: true })); })()`)
  }
  async function clickText(text) {
    await page(`[...document.querySelectorAll('button')].find(button => button.textContent.trim() === ${JSON.stringify(text)}).click()`)
  }
  // 测试全部用例结束后才会出现汇总通知；单用例失败不会提前结束批次。
  async function waitBatchEnded() {
    await waitFor("[...document.querySelectorAll('[role=status]')].some(node => node.textContent.includes('测试结束'))", 'batch finished')
  }
  const copyRequests = () => copyManualRequests({ page, waitFor, clickText, cdp: send, browserCdp: send })
  async function paste(output) {
    const requests = await copyRequests()
    const outputFor = Array.isArray(output) ? index => output[index] : () => output
    await change(allOutputs, manualOutputs(requests, outputFor))
    return requests.map(({ runId }) => runId)
  }
  async function confirmGrade(verdict) {
    // 批次中的每个用例都填入正文后才能一次提交。
    await waitFor("document.querySelector('#grade')?.disabled === false", 'all outputs filled enable submission')
    await page("document.querySelector('#grade').click()")
    await waitFor(`document.querySelector('#run-status')?.textContent.trim() === ${JSON.stringify(verdict)}`, verdict)
  }

  const network = []
  const networkHeaders = new Map()
  socket.addEventListener('message', ({ data }) => {
    const { method, params } = JSON.parse(data)
    if (method === 'Network.requestWillBeSent') network.push(params)
    if (method === 'Network.requestWillBeSentExtraInfo') networkHeaders.set(params.requestId, params.headers)
  })
  await send('Network.enable', { maxPostDataSize: 2_000_000 })
  await send('Page.navigate', { url: origin + '/?problem=001' })
  await waitFor("document.querySelector('h1')?.textContent === '月港酒馆的守夜人'", 'first published problem')
  assert.equal(await page("document.querySelector('label[for=prompt]').textContent"), '系统提示词')
  const tavernDraft = '你是艾琳。只输出 JSON。'
  const testDraft = '保留 002 草稿 {{requirement}}'
  await change('#prompt', tavernDraft)
  await clickText('创建全部运行')
  await waitFor("document.querySelector('#run-status')?.textContent.trim() === '等待导入'", '001 pending run')
  const tavernRun = await page("new URL(location.href).searchParams.get('run')")
  assert.deepEqual(await page("JSON.parse(document.querySelector('#frozen-request').textContent).messages"), [
    { role: 'system', content: tavernDraft },
    { role: 'user', content: '外面下了很大的雨，我可以在这里待到天亮吗？' },
  ])
  await clickText('题库')
  await clickText('需求转测试用例')
  await waitFor("document.querySelector('h1')?.textContent === '需求转测试用例'", 'switch to 002')
  await change('#prompt', testDraft)
  const pendingTavern = await (await fetch(`${origin}/api/runs/${tavernRun}`)).json()
  assert.equal(pendingTavern.problemId, '001')
  assert.equal(pendingTavern.status, 'PENDING')
  assert.match(await page("document.querySelector('#run-id').textContent"), /^001 ·/)
  await paste('{"name":"艾琳","reply":"去炉火边坐吧。"}')
  await confirmGrade('JSON 格式通过；人设表现未自动评价')
  await clickText('题库')
  await clickText('月港酒馆的守夜人')
  await waitFor(`document.querySelector('#prompt')?.value === ${JSON.stringify(tavernDraft)}`, '001 draft restored')
  await clickText('题库')
  await clickText('需求转测试用例')
  await waitFor(`document.querySelector('#prompt')?.value === ${JSON.stringify(testDraft)}`, '002 draft restored')
  await send('Page.navigate', { url: origin + '/?problem=002&run=' + tavernRun })
  await waitFor("document.querySelector('h1')?.textContent === '月港酒馆的守夜人'", 'run determines problem on reload')
  await waitFor("document.querySelector('#run-status')?.textContent.trim() === 'JSON 格式通过；人设表现未自动评价'", 'restored 001 verdict')
  console.log('PASS 001 system slot and manual grading, independent problem drafts and pending run identity')

  await send('Page.navigate', { url: origin + '/?problem=002' })
  await waitFor("document.querySelector('h1')?.textContent === '需求转测试用例'", 'localized problem')
  await change('#prompt', '没有必需变量')
  assert.equal(await page("document.querySelector('button.primary').disabled"), true)
  assert.match(await page("document.querySelector('.field-error').textContent"), /requirement/)
  await change('#prompt', '版本一 {{requirement}}')
  const preview = await page("JSON.parse(document.querySelector('#preview').textContent)")
  await clickText('创建全部运行')
  await waitFor("document.querySelector('#run-status')?.textContent.trim() === '等待导入'", 'frozen run')
  const firstRun = await page("new URL(location.href).searchParams.get('run')")
  const request = await page("JSON.parse(document.querySelector('#frozen-request').textContent)")
  assert.deepEqual(request, { model: 'YOUR_MODEL', messages: preview, stream: false })
  const firstRequests = await copyRequests()
  assert.equal(firstRequests[0].runId, firstRun)
  assert.deepEqual(firstRequests[0].request, request)
  console.log('PASS preview, frozen snapshot and copied terminal request agree')

  const fixtures = JSON.parse(await readFile(join(root, 'content/problems/002/v1/fixtures/case-1.json'), 'utf8'))
  const raw = ' \r\n' + fixtures[0].rawOutput + '\n\t '
  assert.equal(firstRequests.length, 2)
  assert.equal(await page("document.querySelector('#grade').disabled"), true)
  await change(allOutputs, manualOutputs(firstRequests.slice(0, 1), () => raw))
  assert.equal(await page("document.querySelector('#grade').disabled"), true)
  assert.equal(await page("document.querySelector('#run-status').textContent.trim()"), '等待导入')
  // 记录缺项提示后继续验证完整输入和后续场景，最后仍将缺失提示计为失败。
  const missingOutputAlert = await waitFor("document.querySelector('#manual-output-error')?.textContent", 'missing output alert')
  await change(allOutputs, manualOutputs(firstRequests, () => raw))
  await confirmGrade('通过')
  assert.equal(await page("document.querySelector('#graded-raw').textContent"), raw)
  console.log('PASS incomplete output cannot grade, complete output retains original text')

  await change('#prompt', '版本二 {{requirement}}')
  await clickText('新建全部运行')
  await waitFor(`new URL(location.href).searchParams.get('run') !== ${JSON.stringify(firstRun)}`, 'new run')
  const second = await page("new URL(location.href).searchParams.get('run')")
  assert.match(await page("JSON.parse(document.querySelector('#frozen-request').textContent).messages[0].content"), /^版本二/)
  await paste(raw)
  await confirmGrade('通过')
  assert.equal(await page("document.querySelector('#graded-raw').textContent"), raw)
  const previous = await (await fetch(`${origin}/api/runs/${firstRun}`)).json()
  const current = await (await fetch(`${origin}/api/runs/${second}`)).json()
  assert.deepEqual([current.rawOutput, current.verdict, current.checks], [previous.rawOutput, previous.verdict, previous.checks])
  assert.match(previous.messages[0].content, /^版本一/)
  console.log('PASS complete outputs preserve the same result on independent immutable runs')

  await clickText('新建全部运行')
  await waitFor("document.querySelector('#grade') !== null", 'third run')
  await paste(fixtures[3].rawOutput)
  await confirmGrade('答案错误')
  assert.match(await page("document.querySelector('.checks .field-error').textContent"), /长度 5 应为 false/)
  await send('Page.reload')
  await waitFor("document.querySelector('#run-status')?.textContent.trim() === '答案错误'", 'reload saved verdict')
  assert.equal(await page("document.querySelector('#graded-raw').textContent"), fixtures[3].rawOutput)
  await clickText('新建全部运行')
  await waitFor("document.querySelector('#grade') !== null", 'fourth run')
  await paste(fixtures[1].rawOutput)
  await confirmGrade('格式错误')
  assert.equal(await page("document.querySelector('#graded-raw').textContent"), fixtures[1].rawOutput)
  await send('Emulation.setDeviceMetricsOverride', { width: 390, height: 844, deviceScaleFactor: 1, mobile: true })
  assert.equal(await page("document.documentElement.scrollWidth === window.innerWidth"), true)
  await clickText('复制正文')
  await waitFor("document.querySelector('[role=status]')?.textContent === '正文已复制。'", 'copied original answer')
  assert.equal(await page('navigator.clipboard.readText()'), fixtures[1].rawOutput)
  console.log('PASS wrong answer, format error, result after refresh and mobile layout')

  await send('Emulation.clearDeviceMetricsOverride')
  let modelOutput = raw
  const primary = await modelMock(origin, () => modelOutput)
  const other = await modelMock(origin, () => modelOutput)
  mocks.push(primary, other)
  const canary = 'test-only-' + randomUUID()
  const keyPresent = record => record.headers.authorization === 'Bearer ' + canary
  const lastModel = mock => mock.records.filter(row => row.method === 'GET' || row.method === 'POST').at(-1)
  const runId = () => page("new URL(location.href).searchParams.get('run')")
  async function startDirect() {
    const before = await runId()
    await clickText('测试全部用例')
    await waitFor(`new URL(location.href).searchParams.get('run') !== ${JSON.stringify(before)}`, 'new direct run')
  }
  const persisted = async () => (await fetch(`${origin}/api/runs/${await runId()}`)).json()
  const status = text => waitFor(`document.querySelector('#run-status')?.textContent.trim() === ${JSON.stringify(text)}`, text)
  const resultState = ({ rawOutput, verdict, checks }) => [rawOutput, verdict, checks]
  const saveConnection = () => clickText('保存连接')
  const settingsOpen = () => clickText('配置模型')
  const modelTest = async () => {
    await clickText('测试连接')
    await waitFor("document.querySelector('#model-feedback')?.textContent.includes('连接成功')", 'connection test')
  }
  await settingsOpen()
  await change('#model-base', primary.origin + '/api///')
  await change('#model-key', canary)
  await saveConnection()
  assert.equal(await page("document.querySelector('#model-base').value"), primary.origin + '/api')
  await page("document.cookie = 'practice_test=present; SameSite=Lax'; fetch('/api/health').then(response => response.ok)")
  primary.behavior('list-error')
  await clickText('获取模型列表')
  await waitFor("document.querySelector('#model-feedback')?.textContent.includes('手填')", 'manual model after list error')
  primary.behavior('normal')
  await clickText('获取模型列表')
  await waitFor("document.querySelector('#available-models')?.options.length === 2", 'optional models list')
  await change('#model-id', 'example-model')
  await page("document.querySelector('#model-stream').click()")
  await saveConnection()
  await modelTest()
  assert.equal(keyPresent(lastModel(primary)), true)
  assert.ok(network.some(row => row.request.url.startsWith(origin + '/api/') &&
    Object.values(networkHeaders.get(row.requestId) ?? {}).some(value => value.includes('practice_test=present'))))
  assert.equal(lastModel(primary).headers.cookie, undefined)
  assert.equal(lastModel(primary).headers.referer, undefined)
  assert.equal(await page(`JSON.stringify(localStorage).includes(${JSON.stringify(canary)})`), false)
  assert.equal(await page(`JSON.stringify(sessionStorage).includes(${JSON.stringify(canary)})`), false)
  await clickText('返回练习')
  await change('#prompt', 'M2 中文 {{requirement}}')
  await clickText('浏览器直连')
  const directPreview = await page("JSON.parse(document.querySelector('#preview').textContent)")
  await startDirect()
  await status('通过')
  const ordinaryRun = await persisted()
  assert.equal(ordinaryRun.mode, 'DIRECT')
  assert.equal(ordinaryRun.reported.modelId, 'example-model')
  assert.equal(ordinaryRun.reported.finishReason, 'stop')
  assert.ok(Number.isInteger(ordinaryRun.reported.durationMs))
  assert.deepEqual(resultState(ordinaryRun), resultState(previous))
  // 测试全部用例会按顺序调用模型；这里核对第一个用例（页面焦点）的请求。
  const firstCaseCall = primary.records.find(row => row.method === 'POST' && row.body &&
    JSON.stringify(JSON.parse(row.body).messages) === JSON.stringify(directPreview))
  assert.deepEqual(JSON.parse(firstCaseCall.body), { model: 'example-model', messages: directPreview, stream: false })
  assert.deepEqual(ordinaryRun.messages, directPreview)

  await settingsOpen()
  await page("document.querySelector('#model-stream').click()")
  await saveConnection()
  await clickText('返回练习')
  await startDirect()
  await status('通过')
  assert.notEqual(await runId(), ordinaryRun.runId)
  assert.deepEqual(resultState(await persisted()), resultState(previous))
  const streamCaseCall = primary.records.find(row => row.method === 'POST' && row.body &&
    JSON.parse(row.body).stream === true && JSON.stringify(JSON.parse(row.body).messages) === JSON.stringify(directPreview))
  assert.deepEqual(JSON.parse(streamCaseCall.body), { model: 'example-model', messages: directPreview, stream: true })
  console.log('PASS real browser, Java and SQLite grade matching JSON, SSE and terminal output byte-for-byte')

  async function failResult({ data }) {
    const { method, params } = JSON.parse(data)
    if (method !== 'Fetch.requestPaused') return
    await send('Fetch.fulfillRequest', { requestId: params.requestId, responseCode: 503,
      responseHeaders: [{ name: 'Content-Type', value: 'application/json' }],
      body: Buffer.from('{"code":"TEMPORARILY_UNAVAILABLE"}').toString('base64') })
  }
  socket.addEventListener('message', failResult)
  await send('Fetch.enable', { patterns: [{ urlPattern: origin + '/api/runs/*/result' }] })
  const postsBeforeSaveFailure = primary.records.filter(row => row.method === 'POST').length
  try {
    await startDirect()
    await status('结果待保存')
    assert.equal((await persisted()).status, 'PENDING')
    await waitBatchEnded()
    // 第一个用例保存失败后批次停止：第二个用例不再调用模型，并标为已跳过。
    assert.equal(primary.records.filter(row => row.method === 'POST').length, postsBeforeSaveFailure + 1)
    assert.match(await page("document.querySelector('.batch').textContent"), /已跳过/)
  } finally {
    socket.removeEventListener('message', failResult)
    await send('Fetch.disable')
  }
  const postsBeforeRetry = primary.records.filter(row => row.method === 'POST').length
  await clickText('重新保存结果')
  await status('通过')
  assert.equal(primary.records.filter(row => row.method === 'POST').length, postsBeforeRetry)
  console.log('PASS retry saves the completed result without requesting the model again')

  primary.behavior('stall')
  const beforeCancel = primary.disconnected()
  const postsBeforeStop = primary.records.filter(row => row.method === 'POST').length
  await startDirect()
  await waitFor("document.querySelector('#direct-text')?.textContent.includes('cases')", 'visible streamed fragment')
  await clickText('停止请求')
  await status('已取消')
  await waitBatchEnded()
  // 用户停止后，当前用例取消，后续用例不调用模型。
  assert.equal(primary.records.filter(row => row.method === 'POST').length, postsBeforeStop + 1)
  assert.match(await page("document.querySelector('.batch').textContent"), /已跳过/)
  assert.equal((await persisted()).verdict, null)
  assert.equal((await persisted()).rawOutput, null)
  assert.equal(await page("document.querySelector('#direct-text').textContent"), raw)
  await until(() => primary.disconnected() > beforeCancel, 'browser closes canceled HTTP stream')

  primary.behavior('truncated')
  await startDirect()
  await status('执行失败')
  const failed = await persisted()
  assert.deepEqual([failed.failureCode, failed.rawOutput, failed.verdict, failed.checks], ['TRUNCATED', null, null, null])
  await clickText('转手动运行')
  assert.equal(await page("document.querySelector('#prompt').value"), 'M2 中文 {{requirement}}')
  await clickText('新建全部运行')
  await status('等待导入')
  assert.equal((await persisted()).mode, 'D0')
  assert.equal(JSON.parse(await page("document.querySelector('#frozen-request').textContent")).model, 'YOUR_MODEL')
  assert.equal(await page(`document.querySelector('#frozen-request').textContent.includes(${JSON.stringify(canary)})`), false)
  console.log('PASS cancellation closes stream, truncated runs do not grade, manual fallback retains the draft')

  await clickText('浏览器直连')
  for (const [behavior, message] of [
    [401, '鉴权'], [404, '不存在'], [429, '额度'], [503, 'HTTP 503'],
    ['cors', '无法读取'], ['preflight', '无法读取'],
    ['redirect:' + other.origin + '/api/chat/completions', '无法读取'],
  ]) {
    primary.behavior(behavior)
    const beforePosts = primary.records.filter(row => row.method === 'POST').length
    await startDirect()
    await status('执行失败')
    await waitBatchEnded()
    assert.match(await page("document.querySelector('[role=alert]').textContent"), new RegExp(message))
    assert.equal((await persisted()).verdict, null)
    // 002 已发布版本有两个用例，每个用例各调用一次模型；预检失败不发送请求。
    assert.equal(primary.records.filter(row => row.method === 'POST').length, beforePosts + (behavior === 'preflight' ? 0 : 2))
  }
  assert.equal(other.records.length, 0)
  assert.ok(primary.records.some(row => row.method === 'OPTIONS'
    && row.headers['access-control-request-headers'] === 'authorization,content-type'))
  console.log('PASS browser maps HTTP, preflight, unreadable CORS and rejected redirect without fallback requests')

  primary.behavior('stall')
  await startDirect()
  await waitFor("document.querySelector('#direct-text')?.textContent.includes('cases')", 'stream pending before refresh')
  const pendingId = await runId()
  const beforeReload = primary.records.length
  await send('Page.reload')
  await waitFor("document.querySelector('#run-status')?.textContent.includes('直连未结束') || document.querySelector('#run-status')?.textContent.includes('已取消')", 'restore direct run')
  assert.equal(await runId(), pendingId)
  assert.equal(primary.records.length, beforeReload)
  const afterReload = await persisted()
  assert.equal(afterReload.verdict, null)
  primary.behavior('normal')
  await settingsOpen()
  await modelTest()
  assert.equal(lastModel(primary).headers.authorization, undefined)
  await change('#model-key', canary)
  await page("document.querySelector('#remember-key').click()")
  await saveConnection()
  await send('Page.reload')
  await waitFor("document.querySelector('h1')?.textContent === '需求转测试用例'", 'refresh persisted configuration')
  await settingsOpen()
  await modelTest()
  assert.equal(keyPresent(lastModel(primary)), true)

  const isolated = await chromeJson('/json/new?' + encodeURIComponent(origin), { method: 'PUT' })
  const isolatedSocket = new WebSocket(isolated.webSocketDebuggerUrl)
  await once(isolatedSocket, 'open')
  try {
    const reply = new Promise(resolve => isolatedSocket.addEventListener('message', ({ data }) => {
      const response = JSON.parse(data)
      if (response.id === 1) resolve(response.result.result.value)
    }))
    isolatedSocket.send(JSON.stringify({ id: 1, method: 'Runtime.evaluate', params: {
      expression: '[Object.keys(sessionStorage).length, Object.keys(localStorage).length]', returnByValue: true,
    } }))
    assert.deepEqual(await reply, [0, 1])
  } finally {
    isolatedSocket.close()
    await fetch(`http://127.0.0.1:${cdpPort}/json/close/${isolated.id}`)
  }

  await change('#model-base', other.origin + '/v1')
  await change('#model-key', canary)
  await send('Page.enable')
  async function confirmTarget(accept) {
    const dialog = new Promise(resolve => {
      function opening({ data }) {
        if (JSON.parse(data).method !== 'Page.javascriptDialogOpening') return
        socket.removeEventListener('message', opening)
        resolve()
      }
      socket.addEventListener('message', opening)
    })
    const saving = saveConnection()
    await dialog
    await send('Page.handleJavaScriptDialog', { accept })
    await saving
  }
  await confirmTarget(false)
  assert.equal(other.records.length, 0)
  assert.equal(await page("JSON.stringify(localStorage).includes(location.hostname + ':' + " + new URL(primary.origin).port + ")"), true)
  await confirmTarget(true)
  assert.equal(await page('Object.keys(sessionStorage).length'), 0)
  await modelTest()
  assert.equal(lastModel(other).headers.authorization, undefined)
  await change('#model-key', canary)
  await saveConnection()
  await clickText('清除 Key')
  await modelTest()
  assert.equal(lastModel(other).headers.authorization, undefined)
  console.log('PASS Key is memory-only by default, opt-in survives same-tab refresh, independent tab and target switch clear access')

  await change('#model-key', canary)
  await saveConnection()
  await clickText('返回练习')
  other.behavior('echo')
  await startDirect()
  await status('执行失败')
  assert.equal((await persisted()).verdict, null)
  assert.equal(await page(`document.body.textContent.includes(${JSON.stringify(canary)})`), false)
  other.behavior('normal')
  modelOutput = `<img src="${other.origin}/probe"><script type="application/json">{"probe":1}</script>
[probe](${other.origin}/probe)`
  await startDirect()
  await status('格式错误')
  assert.equal(await page("document.querySelector('#graded-raw').textContent"), modelOutput)
  assert.equal(await page("document.querySelector('#graded-raw').children.length"), 0)
  assert.equal(other.records.some(row => row.url === '/probe'), false)
  assert.ok(network.some(row => row.request.url === origin + '/api/runs' && row.request.method === 'POST'))
  assert.ok(network.filter(row => row.request.url.startsWith(origin + '/')).every(row =>
    !JSON.stringify([row.request, networkHeaders.get(row.requestId)]).includes(canary)))
  assert.equal(await page(`JSON.stringify(localStorage).includes(${JSON.stringify(canary)})`), false)
  assert.equal(await page(`JSON.stringify(sessionStorage).includes(${JSON.stringify(canary)})`), false)
  await settingsOpen()
  await clickText('删除连接')
  assert.equal(await page('localStorage.length + sessionStorage.length'), 0)
  assert.ok(children.every(({ log }) => !log.includes(canary)))
  for (const file of ['practice.sqlite3', 'practice.sqlite3-wal']) {
    const bytes = await readFile(join(temp, file)).catch(error => {
      if (file.endsWith('-wal') && error.code === 'ENOENT') return Buffer.alloc(0)
      throw error
    })
    assert.equal(bytes.includes(canary), false)
  }
  console.log('PASS model content is inert text, Key echo never grades, platform and non-sensitive storage contain no canary')

  const violations = "[...window.cspViolations]"
  await page("window.cspViolations = []; document.addEventListener('securitypolicyviolation', event => window.cspViolations.push(event.effectiveDirective))")
  await page(`fetch(${JSON.stringify(other.origin.replace('127.0.0.1', '127.0.0.2') + '/probe')}).catch(() => false)`)
  await waitFor(`${violations}.includes('connect-src')`, 'candidate excludes non-approved HTTP loopback addresses')
  await page(`(() => {
    const script = document.createElement('script'); script.src = ${JSON.stringify(other.origin + '/probe')};
    document.head.append(script);
    const object = document.createElement('object'); object.data = '/api/health'; document.body.append(object);
  })()`)
  await waitFor(`${violations}.includes('script-src-elem') && ${violations}.includes('object-src')`, 'candidate denies external scripts and objects')
  assert.equal(other.records.some(row => row.url === '/probe'), false)

  const httpsModel = 'https://promptlab-csp.invalid/v1/models'
  async function checkHttpsMatching(allowed, site) {
    let intercepted = false
    async function fulfill({ data }) {
      const { method, params } = JSON.parse(data)
      if (method !== 'Fetch.requestPaused') return
      intercepted = true
      await send('Fetch.fulfillRequest', { requestId: params.requestId, responseCode: 200,
        responseHeaders: [{ name: 'Access-Control-Allow-Origin', value: site }],
        body: Buffer.from('preview-only').toString('base64') })
    }
    socket.addEventListener('message', fulfill)
    await send('Fetch.enable', { patterns: [{ urlPattern: httpsModel }] })
    try {
      assert.equal(await page(`fetch(${JSON.stringify(httpsModel)}).then(res => res.text()).catch(() => false)`),
        allowed ? 'preview-only' : false)
      assert.equal(intercepted, allowed)
    } finally {
      socket.removeEventListener('message', fulfill)
      await send('Fetch.disable')
    }
  }
  await send('Page.navigate', { url: origin + '/?problem=002' })
  await waitFor("document.querySelector('.case-text')?.textContent.includes('6 至 12')", 'first 002/v2 case')
  await clickText('手动运行')
  const sharedDraft = '两个用例共用 {{requirement}}'
  await change('#prompt', sharedDraft)
  await clickText('创建全部运行')
  await waitFor("document.querySelector('#run-id')?.textContent.includes('v2 · case-1')", 'case 1 frozen')
  const case1Run = await page("new URL(location.href).searchParams.get('run')")
  await clickText('用例 2')
  assert.equal(await page("document.querySelector('#prompt').value"), sharedDraft)
  assert.match(await page("document.querySelector('.case-text').textContent"), /3 至 8/)
  assert.match(await page("document.querySelector('#preview').textContent"), /3 至 8/)
  assert.match(await page("document.querySelector('#frozen-request').textContent"), /6 至 12/)
  await paste(fixtures[0].rawOutput)
  await confirmGrade('通过')
  assert.match(await page("document.querySelector('#run-heading').textContent"), /case-1/)
  assert.equal((await (await fetch(`${origin}/api/runs/${case1Run}`)).json()).caseId, 'case-1')

  // 再次测试：一次为两个用例各建立运行，焦点回到第一个用例。
  await clickText('新建全部运行')
  await waitFor("document.querySelector('#run-id')?.textContent.includes('v2 · case-1') && document.querySelector('#grade')", 'two case runs frozen')
  const case2Fixtures = JSON.parse(await readFile(join(root, 'content/problems/002/v2/fixtures/case-2.json'), 'utf8'))
  const batchRunIds = await paste([fixtures[0].rawOutput, case2Fixtures[0].rawOutput])
  assert.equal(batchRunIds.length, 2)
  await confirmGrade('通过')
  const [graded1, graded2] = await Promise.all(batchRunIds.map(id => fetch(`${origin}/api/runs/${id}`).then(response => response.json())))
  assert.equal(graded1.caseId, 'case-1')
  assert.equal(graded1.verdict, 'PASSED')
  assert.equal(graded2.caseId, 'case-2')
  assert.equal(graded2.verdict, 'PASSED')
  // 批次中的另一个用例可以从结果区切换查看，焦点随之变化。
  await page("[...document.querySelectorAll('.batch button')].find(button => button.textContent.includes('case-2')).click()")
  await waitFor("document.querySelector('#run-heading')?.textContent.includes('case-2')", 'case 2 focused')
  assert.equal(await page("document.querySelector('#run-id').textContent.includes('v2 · case-2')"), true)
  await send('Page.reload')
  await waitFor("document.querySelector('.case-text')?.textContent.includes('3 至 8')", 'restored run selects case 2')
  assert.match(await page("document.querySelector('#run-heading').textContent"), /case-2/)
  assert.equal(await page("document.querySelectorAll('.batch .case').length"), 2)
  console.log('PASS two cases share a draft, freeze separately, and are graded against their own boundaries')

  // 手动批次中一个用例提交失败：其余用例照常保存；失败用例保留正文，可以再次提交。
  await clickText('新建全部运行')
  await waitFor("document.querySelector('#grade') !== null", 'batch for partial failure')
  const partialIds = await paste([fixtures[0].rawOutput, case2Fixtures[0].rawOutput])
  assert.equal(partialIds.length, 2)
  const failingId = partialIds[1]
  async function failOneResult({ data }) {
    const { method, params } = JSON.parse(data)
    if (method !== 'Fetch.requestPaused') return
    if (!params.request.url.includes(failingId)) {
      await send('Fetch.continueRequest', { requestId: params.requestId })
      return
    }
    await send('Fetch.fulfillRequest', { requestId: params.requestId, responseCode: 503,
      responseHeaders: [{ name: 'Content-Type', value: 'application/json' }],
      body: Buffer.from('{"code":"TEMPORARILY_UNAVAILABLE"}').toString('base64') })
  }
  socket.addEventListener('message', failOneResult)
  await send('Fetch.enable', { patterns: [{ urlPattern: origin + '/api/runs/*/result' }] })
  try {
    await page("document.querySelector('#grade').click()")
    await waitFor("document.querySelector('[role=alert]') && document.querySelector('#grade')?.disabled === false", 'first case graded, second still pending')
    assert.deepEqual((await copyRequests()).map(({ runId }) => runId), [failingId])
    const retained = JSON.parse(await page(`document.querySelector(${JSON.stringify(allOutputs)}).value`))
    assert.equal(retained.find(({ runId }) => runId === failingId)?.rawOutput, case2Fixtures[0].rawOutput)
    assert.equal(await page("document.querySelector('#grade').disabled"), false)
    assert.equal((await (await fetch(`${origin}/api/runs/${partialIds[0]}`)).json()).verdict, 'PASSED')
    assert.equal((await (await fetch(`${origin}/api/runs/${failingId}`)).json()).status, 'PENDING')
  } finally {
    socket.removeEventListener('message', failOneResult)
    await send('Fetch.disable')
  }
  await page("document.querySelector('#grade').click()")
  await waitFor("document.querySelector('#grade') === null", 'failed case submitted on retry')
  assert.equal((await (await fetch(`${origin}/api/runs/${failingId}`)).json()).verdict, 'PASSED')
  console.log('PASS manual batch keeps saved cases when one submission fails and retries only the pending case')

  if (previousRun) {
    await send('Page.navigate', { url: `${origin}/?problem=001&run=${previousRun.run.runId}` })
    await waitFor("document.body.textContent.includes('旧版本')", 'restored 002/v1 problem')
    assert.match(await page("document.querySelector('#run-id').textContent"), /^002 · v1 · case-1/)
    assert.match(await page("document.querySelector('.case-text').textContent"), /6 至 12/)
    assert.match(await page("document.querySelector('#frozen-request').textContent"), /升级前草稿/)
    assert.equal(await page("document.querySelector('button.primary').disabled"), true)
    await paste(fixtures[0].rawOutput)
    await confirmGrade('通过')
    await clickText('切回当前版本')
    await waitFor("[...document.querySelectorAll('button')].some(button => button.textContent.trim() === '用例 2')", 'switch to the real v2 pack')
    assert.equal(await page('new URL(location.href).searchParams.has("run")'), false)
    console.log('PASS v2 starts on the v1 SQLite database and a pending v1 run can be restored, submitted and graded')
  }

  await checkHttpsMatching(true, origin)
  const fixedPort = await freePort()
  const fixed = 'http://127.0.0.1:' + fixedPort
  startPreview(fixedPort, policy.replace(/connect-src[^;]+/, `connect-src 'self' ${primary.origin}`))
  await until(async () => (await fetch(fixed)).ok, 'fixed CSP preview')
  await send('Page.navigate', { url: fixed + '/?locale=en&problem=001' })
  await waitFor("document.documentElement.lang === 'en' && [...document.querySelectorAll('button')].some(button => button.textContent.trim() === 'Manual run')", 'English controls')
  await checkHttpsMatching(false, fixed)
  const allowedBefore = primary.records.filter(row => row.url === '/probe').length
  await page(`fetch(${JSON.stringify(primary.origin + '/probe')}).catch(() => false)`)
  assert.equal(primary.records.filter(row => row.url === '/probe').length, allowedBefore + 1)
  await page(`fetch(${JSON.stringify(other.origin + '/probe')}).catch(() => false)`)
  assert.equal(other.records.some(row => row.url === '/probe'), false)
  await clickText('Configure model')
  assert.equal(await page("document.querySelector('#connection-title').textContent"), 'Model connection')
  await send('Emulation.setDeviceMetricsOverride', { width: 390, height: 844, deviceScaleFactor: 1, mobile: true })
  assert.equal(await page("document.documentElement.scrollWidth === window.innerWidth"), true)
  await send('Emulation.clearDeviceMetricsOverride')
  const embedFailures = []
  socket.addEventListener('message', ({ data }) => {
    const event = JSON.parse(data)
    if (event.method === 'Audits.issueAdded') embedFailures.push(event.params.issue)
  })
  await send('Audits.enable')
  await send('Page.navigate', { url: other.origin + '/embed' })
  await waitFor("document.querySelector('iframe') !== null", 'embedded control page')
  await until(() => embedFailures.some(({ details }) =>
    details.contentSecurityPolicyIssueDetails?.violatedDirective === 'frame-ancestors'), 'frame-ancestors blocks embedding')
  console.log('PASS candidate vs fixed CSP in Chrome, simulated HTTPS matching, resource restrictions and iframe denial')

  assert.match(missingOutputAlert ?? '', /缺少 1 个用例的输出/, 'missing case output is reported')
  console.log('PASS incomplete output shows the missing case error')

} catch (error) {
  for (const { command, log } of children) console.error(command, log.slice(-2200))
  throw error
} finally {
  socket?.close()
  await Promise.all(children.reverse().map(async ({ child }) => {
    if (child.pid && child.exitCode === null && child.signalCode === null) {
      const exit = once(child, 'exit')
      child.kill()
      await exit
    }
  }))
  await Promise.all(mocks.map(mock => mock.close()))
  await rm(temp, { recursive: true, force: true, maxRetries: 5, retryDelay: 100 })
}
