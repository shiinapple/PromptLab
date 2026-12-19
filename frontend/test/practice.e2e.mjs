import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { access, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises'
import { createServer } from 'node:net'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { once } from 'node:events'
import { setTimeout as sleep } from 'node:timers/promises'
import { randomUUID } from 'node:crypto'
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
  const waitForBackend = () => until(async () => (await fetch(`${api}/api/health`)).ok, 'Spring readiness', 1200)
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
    const found = await page(`(() => { const button = [...document.querySelectorAll('button')].find(button => button.textContent.trim() === ${JSON.stringify(text)}); button?.click(); return Boolean(button) })()`)
    assert.ok(found, `No button "${text}" among: ${await page("[...document.querySelectorAll('button')].map(b => b.textContent.trim()).join(' | ')")}`)
  }
  // 目录里的题目按钮文字是“题号 + 标题 + 分类”，按题号前缀点击。
  async function clickSide(id) {
    const found = await page(`(() => { const item = [...document.querySelectorAll('.side-item')].find(node => node.textContent.trim().startsWith(${JSON.stringify(id)})); item?.click(); return Boolean(item) })()`)
    assert.ok(found, `No side item ${id}`)
  }
  async function fileInput(filename) {
    const { root: document } = await send('DOM.getDocument')
    const { nodeId } = await send('DOM.querySelector', { nodeId: document.nodeId, selector: '#response-file' })
    await send('DOM.setFileInputFiles', { nodeId, files: [filename] })
  }
  async function confirmGrade(verdict) {
    assert.equal(await page("document.querySelector('#grade').disabled"), true)
    await page("document.querySelector('#confirm').click()")
    await waitFor("document.querySelector('#grade')?.disabled === false", 'confirmation enables submission')
    await page("document.querySelector('#grade').click()")
    await waitFor(`document.querySelector('#run-status')?.textContent.trim() === ${JSON.stringify(verdict)}`, verdict)
      .catch(async err => { throw new Error(err.message + ' · ' + await page("document.querySelector('.feedback.error')?.textContent ?? document.querySelector('#run-status')?.textContent")) })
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
  await clickText('创建运行')
  await waitFor("document.querySelector('#run-status')?.textContent.trim() === '等待导入'", '001 pending run')
  const tavernRun = await page("new URL(location.href).searchParams.get('run')")
  assert.deepEqual(await page("JSON.parse(document.querySelector('#frozen-request').textContent).messages"), [
    { role: 'system', content: tavernDraft },
    { role: 'user', content: '外面下了很大的雨，我可以在这里待到天亮吗？' },
  ])
  await clickSide('002')
  await waitFor("document.querySelector('h1')?.textContent === '需求转测试用例'", 'switch to 002')
  await change('#prompt', testDraft)
  const pendingTavern = await (await fetch(`${origin}/api/runs/${tavernRun}`)).json()
  assert.equal(pendingTavern.problemId, '001')
  assert.equal(pendingTavern.status, 'PENDING')
  assert.match(await page("document.querySelector('#run-id').textContent"), /^001 ·/)
  await change('#raw', '{"name":"艾琳","reply":"去炉火边坐吧。"}')
  await confirmGrade('JSON 格式通过；内容未自动评价')
  await clickSide('001')
  await waitFor(`document.querySelector('#prompt')?.value === ${JSON.stringify(tavernDraft)}`, '001 draft restored')
  await clickSide('002')
  await waitFor(`document.querySelector('#prompt')?.value === ${JSON.stringify(testDraft)}`, '002 draft restored')
  await send('Page.navigate', { url: origin + '/?problem=002&run=' + tavernRun })
  await waitFor("document.querySelector('h1')?.textContent === '月港酒馆的守夜人'", 'run determines problem on reload')
  await waitFor("document.querySelector('#run-status')?.textContent.trim() === 'JSON 格式通过；内容未自动评价'", 'restored 001 verdict')
  console.log('PASS 001 system slot and manual grading, independent problem drafts and pending run identity')

  await send('Page.navigate', { url: origin + '/?problem=002' })
  await waitFor("document.querySelector('h1')?.textContent === '需求转测试用例'", 'localized problem')
  await change('#prompt', '没有必需变量')
  assert.equal(await page("document.querySelector('button.primary').disabled"), true)
  assert.match(await page("document.querySelector('.field-error').textContent"), /requirement/)
  await change('#prompt', '版本一 {{requirement}}')
  const preview = await page("JSON.parse(document.querySelector('#preview').textContent)")
  await clickText('创建运行')
  await waitFor("document.querySelector('#run-status')?.textContent.trim() === '等待导入'", 'frozen run')
  const firstRun = await page("new URL(location.href).searchParams.get('run')")
  const request = await page("JSON.parse(document.querySelector('#frozen-request').textContent)")
  assert.deepEqual(request, { model: 'YOUR_MODEL', messages: preview, stream: false })
  await send('Browser.setDownloadBehavior', { behavior: 'allow', downloadPath: temp })
  await clickText('下载请求')
  const requestFile = join(temp, `request-case-1-${firstRun}.json`)
  await until(() => access(requestFile).then(() => true, () => false), 'request file')
  assert.deepEqual(JSON.parse(await readFile(requestFile, 'utf8')), request)
  await send('Browser.grantPermissions', { origin, permissions: ['clipboardReadWrite', 'clipboardSanitizedWrite'] })
  await send('Page.bringToFront')
  await clickText('复制请求')
  await waitFor("document.querySelector('[role=status]')?.textContent === '请求已复制。'", 'copied request')
  assert.deepEqual(JSON.parse(await page('navigator.clipboard.readText()')), request)
  console.log('PASS preview, frozen snapshot, downloaded and copied request agree')

  const fixtures = JSON.parse(await readFile(join(root, 'content/problems/002/v1/fixtures/case-1.json'), 'utf8'))
  const raw = ' \r\n' + fixtures[0].rawOutput + '\n\t '
  const failedFile = join(temp, 'failed.json')
  const successFile = join(temp, 'response.json')
  const envelope = (content, reason) => JSON.stringify({ choices: [{ finish_reason: reason, message: { content } }] })
  await writeFile(failedFile, envelope(raw, 'length'))
  await fileInput(failedFile)
  await waitFor("document.querySelector('[role=alert]')?.textContent.includes('未正常结束')", 'truncation rejected')
  assert.equal(await page("document.querySelector('#raw').value"), '')
  assert.equal(await page("document.querySelector('#run-status').textContent.trim()"), '等待导入')
  await writeFile(successFile, envelope(raw, 'stop'))
  await fileInput(successFile)
  await waitFor("document.querySelector('#confirm')?.disabled === false", 'file imported')
  await confirmGrade('通过')
  assert.equal(await page("document.querySelector('#graded-raw').textContent"), raw)
  console.log('PASS truncated envelope never grades, valid file retains original text')

  await change('#prompt', '版本二 {{requirement}}')
  await clickText('新建运行')
  await waitFor(`new URL(location.href).searchParams.get('run') !== ${JSON.stringify(firstRun)}`, 'new run')
  const second = await page("new URL(location.href).searchParams.get('run')")
  assert.match(await page("JSON.parse(document.querySelector('#frozen-request').textContent).messages[0].content"), /^版本二/)
  async function paste(text) {
    await page(`(() => { const data = new DataTransfer(); data.setData('text/plain', ${JSON.stringify(text)});
      document.querySelector('#raw').dispatchEvent(new ClipboardEvent('paste', { clipboardData: data })); })()`)
  }
  await paste(raw)
  await confirmGrade('通过')
  assert.equal(await page("document.querySelector('#graded-raw').textContent"), raw)
  const previous = await (await fetch(`${origin}/api/runs/${firstRun}`)).json()
  const current = await (await fetch(`${origin}/api/runs/${second}`)).json()
  assert.deepEqual([current.rawOutput, current.verdict, current.checks], [previous.rawOutput, previous.verdict, previous.checks])
  assert.match(previous.messages[0].content, /^版本一/)
  console.log('PASS paste and file preserve the same result on independent immutable runs')

  await clickText('新建运行')
  await waitFor("document.querySelector('#raw') !== null", 'third run')
  await paste(fixtures[3].rawOutput)
  await confirmGrade('答案错误')
  assert.match(await page("document.querySelector('.checks .field-error').textContent"), /5 应为 false，实际为 true/)
  await send('Page.reload')
  await waitFor("document.querySelector('#run-status')?.textContent.trim() === '答案错误'", 'reload saved verdict')
  assert.equal(await page("document.querySelector('#graded-raw').textContent"), fixtures[3].rawOutput)
  await clickText('新建运行')
  await waitFor("document.querySelector('#raw') !== null", 'fourth run')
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
    await clickText('运行并判题')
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
  assert.equal(ordinaryRun.judgedBy, 'client')
  assert.equal(ordinaryRun.score, 100)
  assert.equal(ordinaryRun.reported.modelId, 'example-model')
  assert.equal(ordinaryRun.reported.finishReason, 'stop')
  assert.ok(Number.isInteger(ordinaryRun.reported.durationMs))
  assert.deepEqual(resultState(ordinaryRun), resultState(previous))
  assert.deepEqual(JSON.parse(lastModel(primary).body), { model: 'example-model', messages: directPreview, stream: false })
  assert.deepEqual(ordinaryRun.messages, directPreview)

  const countCalls = () => primary.records.filter(row => row.method === 'POST').length
  const beforeReview = countCalls()
  await clickText('AI 点评')
  await waitFor("document.body.innerText.includes('确认发送练习内容')", 'review consent')
  await clickText('取消')
  assert.equal(countCalls(), beforeReview)
  await clickText('AI 点评')
  modelOutput = 'Review test: clarify the output format.'
  await clickText('同意并调用一次')
  await waitFor("document.body.innerText.includes('Review test: clarify')", 'feedback returned')
  assert.equal(countCalls(), beforeReview + 1)
  assert.equal(JSON.parse(JSON.parse(lastModel(primary).body).messages[1].content).output, ordinaryRun.rawOutput)
  assert.deepEqual(resultState(await persisted()), resultState(ordinaryRun))
  modelOutput = raw
  console.log('PASS feedback requires explicit consent and leaves the grade unchanged')

  await settingsOpen()
  await page("document.querySelector('#model-stream').click()")
  await saveConnection()
  await clickText('返回练习')
  await startDirect()
  await status('通过')
  assert.notEqual(await runId(), ordinaryRun.runId)
  assert.deepEqual(resultState(await persisted()), resultState(previous))
  assert.deepEqual(JSON.parse(lastModel(primary).body), { model: 'example-model', messages: directPreview, stream: true })
  console.log('PASS real browser, browser grades and SQLite stores matching JSON, SSE, file and paste byte-for-byte')

  async function failResult({ data }) {
    const { method, params } = JSON.parse(data)
    if (method !== 'Fetch.requestPaused') return
    await send('Fetch.fulfillRequest', { requestId: params.requestId, responseCode: 503,
      responseHeaders: [{ name: 'Content-Type', value: 'application/json' }],
      body: Buffer.from('{"code":"TEMPORARILY_UNAVAILABLE"}').toString('base64') })
  }
  socket.addEventListener('message', failResult)
  await send('Fetch.enable', { patterns: [{ urlPattern: origin + '/api/runs/*/result' }] })
  try {
    await startDirect()
    await status('结果待保存')
    assert.equal((await persisted()).status, 'PENDING')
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
  await startDirect()
  await waitFor("document.querySelector('#direct-text')?.textContent.includes('cases')", 'visible streamed fragment')
  await clickText('停止请求')
  await status('已取消')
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
  await clickText('新建运行')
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
    assert.match(await page("document.querySelector('[role=alert]').textContent"), new RegExp(message))
    assert.equal((await persisted()).verdict, null)
    assert.equal(primary.records.filter(row => row.method === 'POST').length, beforePosts + (behavior === 'preflight' ? 0 : 1))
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
  await sleep(850) // A canceled change must not issue a delayed model-list request.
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
  await clickText('创建运行')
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

  await clickText('新建运行')
  await waitFor("document.querySelector('#run-id')?.textContent.includes('v2 · case-2')", 'case 2 frozen')
  await paste(fixtures[0].rawOutput)
  await confirmGrade('答案错误')
  await clickText('新建运行')
  await waitFor("document.querySelector('#raw') !== null", 'new case 2 run')
  const case2Fixtures = JSON.parse(await readFile(join(root, 'content/problems/002/v2/fixtures/case-2.json'), 'utf8'))
  await paste(case2Fixtures[0].rawOutput)
  await confirmGrade('通过')
  await send('Page.reload')
  await waitFor("document.querySelector('.case-text')?.textContent.includes('3 至 8')", 'restored run selects case 2')
  assert.match(await page("document.querySelector('#run-heading').textContent"), /case-2/)
  console.log('PASS two cases share a draft, freeze separately, and are graded against their own boundaries')

  // 终端运行全部用例：为每个用例各建一条待判题运行，命令里带各自的 runId；粘贴终端输出后一次判题。
  await clickText('终端运行全部用例')
  await waitFor("document.querySelector('#manual-command')", 'terminal command created')
  const manualIds = await page("[...document.querySelector('#manual-command').textContent.matchAll(/\"runId\": \"([^\"]+)\"/g)].map(match => match[1])")
  assert.equal(manualIds.length, 2)
  assert.equal(await page("document.querySelector('#batch-summary').textContent.trim()"), '已完成 0/2，通过 0 个。')
  assert.doesNotMatch(await page("document.querySelector('#manual-command').textContent"), /Bearer [A-Za-z0-9]/)
  await change('#manual-pasted', 'not json')
  await clickText('全部判题')
  await waitFor("document.querySelector('#manual-output-error')", 'invalid paste rejected')
  await change('#manual-pasted', JSON.stringify([
    { runId: manualIds[0], rawOutput: fixtures[0].rawOutput },
    { runId: manualIds[1], failed: true },
  ]))
  await clickText('全部判题')
  await waitFor("document.querySelector('#manual-output-error')?.textContent.includes('只重试失败用例')", 'partial batch preserved')
  const retryCommand = await page("document.querySelector('#manual-command').textContent")
  assert.ok(!retryCommand.includes(manualIds[0]) && retryCommand.includes(manualIds[1]))
  assert.equal(await page("document.querySelector('#batch-average strong')"), null)
  await change('#manual-pasted', JSON.stringify([
    { runId: manualIds[1], rawOutput: case2Fixtures[0].rawOutput },
  ]))
  await clickText('全部判题')
  await waitFor("document.querySelector('#batch-summary')?.textContent.trim() === '已完成 2/2，通过 2 个。'", 'terminal batch graded')
  for (const id of manualIds) assert.equal((await (await fetch(`${origin}/api/runs/${id}`)).json()).verdict, 'PASSED')
  assert.match(await page("document.querySelector('#batch-average').textContent"), /100\/100/)
  console.log('PASS terminal batch: every result graded in the browser and persisted')

  await settingsOpen()
  await change('#model-base', primary.origin + '/api')
  await change('#model-id', 'example-model')
  await saveConnection()
  await clickText('返回练习')
  await clickText('浏览器直连')
  modelOutput = fixtures[0].rawOutput
  await waitFor("document.querySelector('#run-all')?.disabled === false", 'run all enabled')
  await page("document.querySelector('#run-all').click()")
  await waitFor("document.querySelector('#batch-summary')?.textContent.trim() === '已完成 2/2，通过 1 个。'", 'batch finished')
  assert.match(await page("document.querySelector('#batch-heading').closest('section').textContent"), /答案错误/)
  assert.match(await page("document.querySelector('#batch-average').textContent"), /[0-9]+\/100/)
  console.log('PASS run all cases calls the model once per case and summarizes each verdict')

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
  await send('Page.navigate', { url: fixed + '/?locale=en' })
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
