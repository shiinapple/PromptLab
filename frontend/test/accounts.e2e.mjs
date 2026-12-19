import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { mkdtemp, readFile, rm } from 'node:fs/promises'
import { createServer } from 'node:net'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { once } from 'node:events'
import { verifyM5 } from './m5.e2e.mjs'
import { setTimeout as sleep } from 'node:timers/promises'

// M4-05：两个预建账号在独立浏览器上下文中的隔离、冲突、退出与重新登录。
// 账号模式使用打包 JAR 的默认 profile，不走 local-practice。

const root = fileURLToPath(new URL('../../', import.meta.url))
const temp = await mkdtemp(join(tmpdir(), 'promptlab-m4-e2e-'))
const children = []
const onboardingOnly = process.argv.includes('--onboarding')
const m5 = process.argv.includes('--m5')
let socket

const ACCOUNTS = {
  alice: { email: 'alice.m4@example.test', password: 'alice-m4-password-1' },
  bob: { email: 'bob.m4@example.test', password: 'bob-m4-password-22' },
  carol: { email: 'carol.m6@example.test', password: 'carol-m6-password-33' },
}

function start(command, args, options = {}) {
  const child = spawn(command, args, { ...options, stdio: ['pipe', 'pipe', 'pipe'] })
  const entry = { child, command, log: '' }
  children.push(entry)
  child.on('error', err => { entry.log += err.message })
  for (const stream of [child.stdout, child.stderr]) {
    stream.on('data', data => { entry.log = (entry.log + data).slice(-12_000) })
  }
  return child
}

async function until(check, label, attempts = 150) {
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

/** 通过 --ops create-user 写入预建账号；密码只经 stdin 传入。 */
async function createUser(jar, database, account) {
  const child = spawn('java', ['-jar', jar, '--ops', 'create-user', account.email], {
    env: { ...process.env, PROMPT_PRACTICE_DB_PATH: database }, stdio: ['pipe', 'pipe', 'pipe'],
  })
  let out = ''
  child.stdout.on('data', data => { out += data })
  child.stderr.on('data', data => { out += data })
  child.stdin.end(`${account.password}\n`)
  const [code] = await once(child, 'exit')
  assert.equal(code, 0, `create-user failed: ${out.slice(-400)}`)
}

try {
  const jar = join(root, 'backend/target/prompt-practice-0.1.0-SNAPSHOT.jar')
  const apiPort = await freePort()
  const api = `http://127.0.0.1:${apiPort}`
  const database = join(temp, 'practice.sqlite3')
  if (!onboardingOnly) {
    for (const account of Object.values(ACCOUNTS)) await createUser(jar, database, account)
  }

  start('java', ['-jar', jar, `--server.port=${apiPort}`, `--prompt-practice.database.path=${database}`,
    `--prompt-practice.admin.emails=${ACCOUNTS.alice.email}`], { cwd: temp })
  await until(async () => (await fetch(`${api}/api/health`)).ok, 'Spring readiness', 1200)

  const webPort = await freePort()
  const origin = `http://127.0.0.1:${webPort}`
  const app = `${origin}/?problem=002`
  const frontend = join(root, 'frontend')
  start(process.execPath, ['--input-type=module', '-e',
    'import { preview } from "vite"; await preview({ preview: { port: Number(process.env.TEST_PORT), strictPort: true } });'],
  { cwd: frontend, env: { ...process.env, PROMPT_PRACTICE_API_PORT: String(apiPort), TEST_PORT: String(webPort) } })
  await until(async () => (await fetch(`${origin}/api/health`)).ok, 'built Vite preview and proxy')

  // 账号模式下匿名访问业务接口必须 401。
  assert.equal((await fetch(`${origin}/api/me`)).status, 401)
  assert.equal((await fetch(`${origin}/api/problems/002/draft`)).status, 401)

  const chrome = process.env.CHROME_BIN ?? (process.platform === 'darwin'
    ? '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome' : 'google-chrome')
  const cdpPort = await freePort()
  start(chrome, ['--headless', '--disable-background-networking', '--no-first-run',
    `--remote-debugging-port=${cdpPort}`, `--user-data-dir=${join(temp, 'chrome')}`, 'about:blank'])
  const browserSocket = await until(async () => {
    const info = await (await fetch(`http://127.0.0.1:${cdpPort}/json/version`)).json()
    return info.webSocketDebuggerUrl
  }, 'Chrome browser endpoint')
  socket = new WebSocket(browserSocket)
  await once(socket, 'open')

  const requestsBySession = new Map()
  let sequence = 0
  const pending = new Map()
  socket.addEventListener('message', ({ data }) => {
    const message = JSON.parse(data)
    if (message.method === 'Network.requestWillBeSent') {
      requestsBySession.get(message.sessionId)?.push(message.params.request)
    }
    const entry = pending.get(message.id)
    if (!entry) return
    pending.delete(message.id)
    if (message.error) entry.reject(new Error(JSON.stringify(message.error)))
    else entry.resolve(message.result)
  })
  function send(method, params = {}, sessionId) {
    const call = new Error('DevTools call: ' + method)
    const id = ++sequence
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => { pending.delete(id); reject(new Error(`DevTools timeout: ${method}`, {cause: call})) }, 45_000)
      pending.set(id, {
        resolve: value => { clearTimeout(timer); resolve(value) },
        reject: err => { clearTimeout(timer); reject(err) },
      })
      socket.send(JSON.stringify(sessionId ? { id, method, params, sessionId } : { id, method, params }))
    })
  }

  /** 为一个独立的浏览器上下文（独立 Cookie）打开页面。 */
  async function openContext() {
    const { browserContextId } = await send('Target.createBrowserContext')
    const { targetId } = await send('Target.createTarget', { url: 'about:blank', browserContextId })
    const { sessionId } = await send('Target.attachToTarget', { targetId, flatten: true })
    await send('Runtime.enable', {}, sessionId)
    await send('Page.enable', {}, sessionId)
    const requests = []
    if (m5) {
      requestsBySession.set(sessionId, requests)
      await send('Network.enable', {}, sessionId)
    }
    const context = {
      sessionId,
      requests,
      cdp: (method, params) => send(method, params, sessionId),
      browserCdp: (method, params) => send(method, { ...params, browserContextId }),
      async page(expression) {
        const response = await send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true }, sessionId)
        if (response.exceptionDetails) throw new Error(response.exceptionDetails.exception?.description ?? 'Chrome evaluation error')
        return response.result.value
      },
      async waitFor(expression, label) {
        if (process.env.E2E_TRACE) console.log('Checking', label)
        return until(() => context.page(expression), label)
      },
      async go(url) {
        // Avoid evaluating selectors against the previous document while navigating.
        const previous = await context.page('performance.timeOrigin')
        await send('Page.navigate', { url }, sessionId)
        await until(() => context.page('performance.timeOrigin !== '+previous+' && document.readyState === "complete"'), 'document loaded')
      },
      async change(id, value) {
        await context.page(`(() => { const node = document.querySelector(${JSON.stringify(id)});
          node.value = ${JSON.stringify(value)}; node.dispatchEvent(new Event('input', { bubbles: true })); })()`)
      },
      async clickText(text) {
        await context.page(`(() => { const node = [...document.querySelectorAll('button')].find(button => button.textContent.trim() === ${JSON.stringify(text)});
          if (!node) throw new Error('missing button: ' + ${JSON.stringify(text)}); node.click(); })()`)
      },
    }
    return context
  }

  async function signIn(context, account) {
    await context.waitFor("document.querySelector('#login-heading')?.textContent === '登录'", 'login form')
    await context.change('input[type=email]', account.email)
    await context.change('input[type=password]', account.password)
    await context.waitFor("document.querySelector('form button[type=submit]')?.disabled === false && document.querySelector('form').checkValidity()", 'login form ready')
    await context.clickText('登录')
    await until(() => context.page("document.querySelector('#prompt') !== null"), 'signed-in workspace', 450)
      .catch(async err => { throw new Error(`${err.message}; page=${await context.page("document.body.innerText.slice(0, 300)")}`) })
  }

  if (process.argv.includes('--email-links')) {
    await verifyEmailLinks({ openContext, origin })
  } else if (onboardingOnly) {
    await verifyFirstPractice({ openContext, signIn, app })
  } else if (m5) {
    await verifyM5({ openContext, signIn, accounts: ACCOUNTS, origin, app, root })
  } else {
    await verifyEmailLinks({ openContext, origin })
    await verifyAccounts({ openContext, signIn, app })
    await verifyAdmin({ openContext, signIn, app })
    await verifyDeletion({ openContext, signIn, app })
    await verifyFirstPractice({ openContext, signIn, app })
  }
} finally {
  socket?.close()
  for (const { child } of children) child.kill()
  await Promise.all(children.map(({ child }) => (child.exitCode === null ? once(child, 'exit') : null)))
  // Chrome 退出后仍可能短暂写入用户目录，清理时重试避免 ENOTEMPTY。
  await rm(temp, { recursive: true, force: true, maxRetries: 10, retryDelay: 200 })
}

/** P7：名单内账号可以新建题目、校验、保存并发布，发布后练习列表立即出现；其他账号看不到入口。 */
/** A signed-out landing must retain the form or the verification result after /api/me returns 401. */
async function verifyEmailLinks({ openContext, origin }) {
  for (const [kind, selector] of [['reset', '#reset-heading'], ['verify', '.account-feedback[role=alert]']]) {
    const browser = await openContext()
    await browser.go(origin + '/#' + kind + '=invalid-test-token')
    await browser.waitFor("document.querySelector('#login-heading') !== null", 'signed out')
    await browser.waitFor(`document.querySelector(${JSON.stringify(selector)}) !== null`, kind + ' survives session check')
    assert.equal(await browser.page('location.hash'), '')
  }
  console.log('PASS signed-out reset and verification links after session check')
}

async function verifyAdmin({ openContext, signIn, app }) {
  const bob = await openContext()
  await bob.go(app)
  await signIn(bob, ACCOUNTS.bob)
  await sleep(300)
  assert.equal(await bob.page("document.querySelector('#admin-toggle') === null"), true)
  assert.equal(await bob.page("fetch('/api/admin/problems').then(r => r.status)"), 403)

  const alice = await openContext()
  await alice.go(app)
  await signIn(alice, ACCOUNTS.alice)
  await alice.waitFor("document.querySelector('#admin-toggle') !== null", 'admin entry')
  await alice.page("document.querySelector('#admin-toggle').click()")
  await alice.waitFor("document.querySelector('#admin-panel .admin-list button') !== null", 'admin problem list')
  await alice.change('#admin-new-id', '909')
  await alice.clickText('新建')
  await alice.waitFor("document.querySelector('#admin-content')?.value.includes('\"problemId\": \"909\"')", 'template draft')
  await alice.page("document.querySelector('#admin-check').click()")
  await alice.waitFor("document.querySelector('#admin-report')?.textContent.includes('校验通过')", 'check passes')
  await alice.page("document.querySelector('#admin-save').click()")
  await alice.waitFor("document.querySelector('#admin-publish')?.disabled === false", 'publish enabled after save')
  await alice.page("document.querySelector('#admin-publish').click()")
  await alice.waitFor("document.querySelector('#admin-panel [role=status]')?.textContent.includes('已发布 909 v1')", 'published')
  await alice.clickText('返回练习')
  await alice.clickText('题库')
  await alice.waitFor("[...document.querySelectorAll('.side-item')].some(b => b.textContent.trim().startsWith('909'))", 'new problem in practice list')
  console.log('PASS P7 admin: create, check, save and publish a problem; non-admins see no entry')
}

/** D20：账号设置中确认后立即删除；会话失效；删除后不能再登录，其他账号不受影响。 */
async function verifyDeletion({ openContext, signIn, app }) {
  const alice = await openContext()
  const carol = await openContext()
  await alice.go(app)
  await signIn(alice, ACCOUNTS.alice)
  await carol.go(app)
  await signIn(carol, ACCOUNTS.carol)
  await carol.waitFor("document.querySelector('#prompt') !== null", 'carol prompt')

  // 打开设置，展开删除账号，确认前按钮不可用。
  await carol.clickText('偏好设置')
  await carol.waitFor("document.querySelector('#settings-panel .account-deletion') !== null", 'deletion section')
  await carol.clickText('删除账号')
  await carol.waitFor("document.querySelector('#settings-panel .account-deletion input[type=checkbox]') !== null", 'deletion confirmation')
  assert.equal(await carol.page("[...document.querySelectorAll('#settings-panel button')].find(b => b.textContent.trim() === '确认删除账号').disabled"), true)
  await carol.page("document.querySelector('#settings-panel .account-deletion input[type=checkbox]').click()")
  await carol.clickText('确认删除账号')

  // 删除成功：回到登录态，原会话的业务接口返回 401。
  await carol.waitFor("document.querySelector('#login-heading')?.textContent === '登录'", 'carol back at login')
  assert.equal(await carol.page("fetch('/api/me').then(r => r.status)"), 401)

  // 删除后无法再登录，错误提示与密码错误一致。
  await carol.change('input[type=email]', ACCOUNTS.carol.email)
  await carol.change('input[type=password]', ACCOUNTS.carol.password)
  await carol.clickText('登录')
  await carol.waitFor("document.querySelector('[role=alert]')?.textContent.includes('邮箱或密码不正确')", 'deleted account cannot sign in')
    .catch(async err => { throw new Error(`${err.message}; alert=${await carol.page("document.querySelector('[role=alert]')?.textContent")}; body=${await carol.page("document.body.innerText.slice(0, 400)")}`) })

  // Alice 不受影响，仍在工作区。
  assert.equal(await alice.page("fetch('/api/me').then(r => r.status)"), 200)

  console.log('PASS M6-08 account deletion: immediate, session revoked, cannot sign in again, other account intact')
}

async function verifyAccounts({ openContext, signIn, app }) {
  const alice = await openContext()
  const bob = await openContext()
  await alice.go(app)
  await alice.waitFor("document.querySelector('#login-heading')?.textContent === '登录'", 'anonymous visitor sees login')
  assert.equal(await alice.page("document.querySelector('#prompt')"), null)

  // Alice 登录，修改草稿并等待服务端保存。
  await signIn(alice, ACCOUNTS.alice)
  const aliceDraft = 'Alice 的草稿 {{requirement}}'
  await alice.waitFor("document.querySelector('#prompt') !== null", 'prompt visible')
  await alice.change('#prompt', aliceDraft)
  await sleep(1500)
  await alice.go(app)
  await alice.waitFor(`document.querySelector('#prompt')?.value === ${JSON.stringify(aliceDraft)}`, 'draft survives reload')

  // Bob 登录：看不到 Alice 的草稿，也看不到历史和归档。
  await bob.go(app)
  await signIn(bob, ACCOUNTS.bob)
  await bob.waitFor("document.querySelector('#prompt') !== null", 'bob prompt')
  assert.notEqual(await bob.page("document.querySelector('#prompt').value"), aliceDraft)
  assert.equal(await bob.page("document.querySelector('#history-heading') !== null"), true)
  assert.match(await bob.page("document.querySelector('#history-heading').closest('section').textContent"), /暂无运行记录/)

  // Alice 创建一次 D0 运行并归档；Bob 的归档列表保持为空。
  await alice.clickText('创建运行')
  await until(() => alice.page("document.querySelector('#run-status')?.textContent.trim() === '等待导入'"), 'alice pending run', 60)
    .catch(async err => { throw new Error(`${err.message}; status=${await alice.page("document.querySelector('#run-status')?.textContent")}; alert=${await alice.page("document.querySelector('[role=alert]')?.textContent")}; run=${await alice.page("new URL(location.href).search")}`) })
  // 只有已判题（COMPLETED）的运行可以归档，所以先提交一份结果。
  await alice.waitFor("document.querySelector('#raw') !== null", 'manual response input')
  await alice.change('#raw', 'not json at all')
  await alice.waitFor("document.querySelector('#confirm') !== null", 'confirm control')
  await alice.page("document.querySelector('#confirm').click()")
  await alice.waitFor("document.querySelector('#grade')?.disabled === false", 'grade enabled')
  await alice.page("document.querySelector('#grade').click()")
  await alice.waitFor("document.querySelector('#grade') === null", 'run graded')
  await until(() => alice.page("[...document.querySelectorAll('button')].some(b => b.textContent.trim() === '归档')"), 'archive button', 60)
    .catch(async err => { throw new Error(`${err.message}; history=${await alice.page("document.querySelector('#history-heading').closest('section').outerHTML.slice(0, 700)")}; runs=${await alice.page("fetch('/api/problems/002/runs').then(r => r.status + ' ' + r.text())")}; status=${await alice.page("document.querySelector('#run-status')?.textContent")}`) })
  await alice.clickText('归档')
  await alice.waitFor("document.querySelector('[data-archived=true]') !== null", 'alice archived run listed')
  await alice.waitFor("[...document.querySelectorAll('button')].some(b => b.textContent.trim() === '取消归档')", 'unarchive offered')
  await bob.go(app)
  await bob.waitFor("document.querySelector('#history-heading') !== null", 'bob reloaded')
  assert.equal(await bob.page("document.querySelector('[data-archived=true]')"), null)
  const bobArchive = await bob.page(`fetch('/api/submissions').then(r => r.json())`)
  assert.deepEqual(bobArchive.items, [])

  // 冲突：Alice 的两个浏览器上下文都读到同一 revision，先保存者成功，后保存者看到冲突提示。
  const aliceSecond = await openContext()
  await aliceSecond.go(app)
  await signIn(aliceSecond, ACCOUNTS.alice)
  await aliceSecond.waitFor("document.querySelector('#prompt')?.value !== undefined && document.querySelector('#prompt')?.value !== ''", 'second context loaded')
  await alice.change('#prompt', 'Alice 上下文一的新版本 {{requirement}}')
  await sleep(1500)
  await aliceSecond.change('#prompt', 'Alice 上下文二的冲突版本 {{requirement}}')
  await aliceSecond.waitFor("document.querySelector('[role=alert]')?.textContent.includes('草稿在其他地方已更新')", 'conflict banner in second context')
  assert.equal(await aliceSecond.page("document.querySelector('#prompt').value"), 'Alice 上下文二的冲突版本 {{requirement}}')
  await aliceSecond.clickText('使用服务器版本')
  await aliceSecond.waitFor("document.querySelector('#prompt')?.value === 'Alice 上下文一的新版本 {{requirement}}'", 'server draft adopted')

  // 退出：原会话失效，重新登录后草稿仍在。
  await alice.clickText('退出')
  await alice.waitFor("document.querySelector('#login-heading')?.textContent === '登录'", 'logged out shows login')
  assert.equal(await alice.page(`fetch('/api/me').then(r => r.status)`), 401)
  await signIn(alice, ACCOUNTS.alice)
  await alice.waitFor("document.querySelector('#prompt')?.value === 'Alice 上下文一的新版本 {{requirement}}'", 'draft after re-login')

  // 偏好设置：保存字号后刷新，输入框与编辑器字号都从服务端恢复。
  await alice.clickText('偏好设置')
  await alice.waitFor("document.querySelector('#settings-panel input[type=number]') !== null", 'settings form loaded')
  await alice.change('#settings-panel input[type=number]', '18')
  await alice.clickText('保存偏好')
  await alice.waitFor("document.querySelector('#settings-panel [role=status]')?.textContent.includes('偏好已保存')", 'preferences saved')
  assert.equal(await alice.page("document.querySelector('#prompt').style.fontSize"), '18px')
  await alice.go(app)
  await alice.waitFor("document.querySelector('#prompt')?.style.fontSize === '18px'", 'font size restored after reload')
  await alice.clickText('偏好设置')
  await alice.waitFor("document.querySelector('#settings-panel input[type=number]')?.value === '18'", 'saved font size shown after reload')

  // 账号设置：昵称显示在顶栏；当前密码错误时改密码被拒绝。
  await alice.change('#display-name', '爱丽丝')
  await alice.clickText('保存昵称')
  await alice.waitFor("document.querySelector('#name-form [role=status]')?.textContent.includes('昵称已保存')", 'nickname saved')
  await alice.waitFor("document.querySelector('.account-mail')?.textContent === '爱丽丝'", 'nickname in topbar')
  await alice.change('#current-password', 'definitely-wrong-password')
  await alice.change('#new-password', 'another-long-password-1')
  await alice.clickText('修改密码')
  await alice.waitFor("document.querySelector('#password-form [role=alert]') !== null", 'wrong current password rejected')

  // 错误密码给出统一提示，不泄露账号是否存在。
  await bob.clickText('退出')
  await bob.waitFor("document.querySelector('#login-heading')?.textContent === '登录'", 'bob logged out')
  await bob.change('input[type=email]', ACCOUNTS.bob.email)
  await bob.change('input[type=password]', 'wrong-password-value')
  await bob.clickText('登录')
  await bob.waitFor("document.querySelector('[role=alert]')?.textContent.includes('邮箱或密码不正确')", 'uniform credential error')

  console.log('PASS M4 multi-account browser: isolation, archive, revision conflict, logout and re-login')
}

async function verifyFirstPractice({ openContext, signIn, app }) {
  const visitor = await openContext()
  const account = { email: 'first.practice@example.test', password: 'test-practice-example-45' }
  await visitor.go(app)
  await visitor.waitFor("document.querySelector('#login-heading')", 'new user login')
  await visitor.clickText('注册')
  await visitor.change('input[type=email]', account.email)
  await visitor.change('input[type=password]', account.password)
  await visitor.waitFor("document.querySelector('form button[type=submit]')?.disabled === false && document.querySelector('form').checkValidity()", 'valid registration form')
  await visitor.clickText('注册并进入')
  await visitor.waitFor("!!document.querySelector('.guide') && !!document.querySelector('.lesson-body')", 'first lesson')
    .catch(async err => { throw new Error(err.message + ' ' + await visitor.page("document.body.innerText.slice(0, 240)")) })
  assert.equal(await visitor.page("document.querySelector('[role=alert]')?.textContent ?? ''"), '')
  await visitor.clickText('关闭引导')
  await visitor.waitFor("document.querySelectorAll('.side-item')[1]?.disabled === false", 'first exercise available')
  await visitor.page("document.querySelectorAll('.side-item')[1].click()")
  await visitor.waitFor("document.querySelectorAll('.pane.left .run-options button[aria-pressed]:enabled').length >= 2 && !!document.querySelector('.case-text')", 'lesson cases')
  const first = await visitor.page("document.querySelector('.case-text').textContent")
  await visitor.clickText('用例 2')
  await visitor.waitFor("document.querySelector('.pane.left .run-options button:nth-child(2)')?.getAttribute('aria-pressed') === 'true'", 'lesson case selected')
  assert.notEqual(await visitor.page("document.querySelector('.case-text').textContent"), first)
  await visitor.go(app)
  await visitor.waitFor("!!document.querySelector('#prompt') && [...document.querySelectorAll('button')].some(b => b.textContent.trim() === '创建运行' && !b.disabled)", 'first practice')
  const examples = JSON.parse(await readFile(join(root, 'content/problems/002/v2/fixtures/case-1.json'), 'utf8'))
  const outputs = ['sample attempt 1', examples.find(item => item.verdict === 'PASSED').rawOutput]
  for (const attempt of [1, 2]) {
    await visitor.clickText(attempt === 1 ? '创建运行' : '新建运行')
    await visitor.waitFor("document.querySelector('#raw')", 'pending practice')
    await visitor.change('#raw', outputs[attempt - 1])
    await visitor.page("document.querySelector('#confirm').click()")
    await visitor.waitFor("document.querySelector('#grade')?.disabled === false", 'ready to grade')
    await visitor.page("document.querySelector('#grade').click()")
    await visitor.waitFor("document.querySelectorAll('.runs input[type=checkbox]').length === " + attempt, 'saved attempt')
  }
  await visitor.clickText('练习记录')
  for (const index of [0, 1]) {
    await visitor.page("document.querySelectorAll('.runs input[type=checkbox]')[" + index + "].click()")
    assert.equal(await visitor.page("document.querySelectorAll('.runs input:checked').length"), index + 1)
  }
  await visitor.clickText('对比 2/2')
  await visitor.waitFor("document.querySelectorAll('.comparison article').length === 2", 'compare saved attempts')
  const comparison = await visitor.page("document.querySelector('.comparison').textContent")
  for (const output of outputs) assert.ok(comparison.includes(output))
  assert.match(comparison, /100 \/ 100/)
  await visitor.page("document.querySelector('.modal-x').click()")
  await visitor.clickText('退出')
  await signIn(visitor, account)
  await visitor.waitFor("[...document.querySelectorAll('button')].some(b => b.textContent.trim() === '返回题库列表' && !b.disabled)", 'workspace fully loaded')
  await visitor.clickText('返回题库列表')
  await visitor.waitFor("document.querySelector('.catalog .actions button')?.textContent.trim() === '继续练习 · 002'", 'resume after login')
    .catch(async err => { throw new Error(err.message + ' ' + await visitor.page("document.body.innerText.slice(0, 420)")) })
  await visitor.page("document.querySelector('.catalog .actions input[type=checkbox]').click()")
  assert.deepEqual(await visitor.page("[...document.querySelectorAll('.problem-table tbody .col-number')].map(el => el.textContent.trim())"), ['002'])
  await visitor.clickText('继续练习 · 002')
  await visitor.waitFor("!!document.querySelector('#prompt')", 'resumed workspace')
  console.log('PASS registration, onboarding, lesson cases, history comparison and progress after signing in again')
}
