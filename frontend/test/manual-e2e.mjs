import assert from 'node:assert/strict'

export const allOutputs = 'textarea:is([aria-label="All outputs"], [aria-label="全部输出"])'

export async function copyManualRequests(browser, { activate = browser.clickText } = {}) {
  const origin = await browser.page('location.origin')
  const english = await browser.page("document.documentElement.lang === 'en'")
  await browser.browserCdp('Browser.grantPermissions', { origin, permissions: ['clipboardReadWrite', 'clipboardSanitizedWrite'] })
  await browser.cdp('Page.bringToFront')
  await browser.page("navigator.clipboard.writeText('')")
  await activate(english ? 'Copy command' : '复制命令')
  await browser.waitFor("navigator.clipboard.readText().then(text => text.includes('PROMPTLAB_REQUESTS_EOF'))", 'copied D0 command')
  await browser.waitFor(`[...document.querySelectorAll('[role=status]')].some(node => node.textContent.trim() === ${JSON.stringify(
    english ? 'Copied. Paste it into the terminal and run it.' : '已复制。粘贴到终端运行即可。'
  )})`, 'copy confirmation')
  const command = await browser.page('navigator.clipboard.readText()')
  const match = command.match(/<<'PROMPTLAB_REQUESTS_EOF'\r?\n([\s\S]*?)\r?\nPROMPTLAB_REQUESTS_EOF(?:\r?\n|$)/)
  assert.ok(match, 'copied command contains the request heredoc')
  const requests = JSON.parse(match[1])
  assert.ok(Array.isArray(requests) && requests.length > 0)
  assert.ok(requests.every(({ runId, request }) => typeof runId === 'string' && runId && request))
  assert.equal(new Set(requests.map(({ runId }) => runId)).size, requests.length)
  return requests
}

export function manualOutputs(requests, outputFor) {
  return JSON.stringify(requests.map(({ runId }, index) => ({ runId, rawOutput: outputFor(index) })))
}
