// @ts-nocheck 原因：frontend 未安装 @types/node，tsconfig 也不含 node 类型；本文件只在 Vite 开发服务器中运行，不进入构建产物。
// 仅开发用：只在 `vite` 开发服务器中启用，供 dev/content-editor.html 读写 content/problems。
// 只允许编辑已有的题目文件；保存时同步重算该版本的 SHA-256 并写回 hashes.json，
// 与后端 ProblemCatalog 的校验口径保持一致（见 ProblemCatalog.loadVersion / digest）。
import { createHash } from 'node:crypto'
import { existsSync, readdirSync, readFileSync, statSync, writeFileSync } from 'node:fs'
import type { IncomingMessage, ServerResponse } from 'node:http'
import { fileURLToPath } from 'node:url'
import type { Plugin } from 'vite'

const PROBLEMS_DIR = fileURLToPath(new URL('../../content/problems/', import.meta.url))
const HASHES_FILE = `${PROBLEMS_DIR}hashes.json`
const RELEASES_FILE = `${PROBLEMS_DIR}releases.json`
const MAX_BODY_BYTES = 2 * 1024 * 1024

// 可编辑文件白名单：<id>/v<n>/ 下的题目定义、模板、Schema、公开用例与 fixtures。
const EDITABLE = /^(\d{3})\/v([1-9]\d*)\/(problem\.json|schema\.json|i18n\/(?:zh-CN|en)\.json|(?:cases|fixtures)\/case-[1-9]\d*\.json)$/
const VARIABLE = /\{\{([a-zA-Z][a-zA-Z0-9_]*)\}\}/g

type Json = Record<string, any>

function readJson(file: string): Json {
  return JSON.parse(readFileSync(file, 'utf8'))
}

function readProblem(id: string, version: number): Json {
  return readJson(`${PROBLEMS_DIR}${id}/v${version}/problem.json`)
}

// 与 ProblemCatalog.loadVersion 读取的文件集合一致。
function versionFiles(id: string, version: number): { files: string[]; slot: { name: string; requiredVariables: string[] } } {
  const problem = readProblem(id, version)
  const caseIds: string[] = Array.isArray(problem.caseIds) ? problem.caseIds : []
  const candidates = [
    'problem.json',
    'schema.json',
    'i18n/zh-CN.json',
    'i18n/en.json',
    ...caseIds.flatMap((caseId) => [`cases/${caseId}.json`, `fixtures/${caseId}.json`]),
  ]
  const slotName = Object.keys(problem.slots ?? {})[0] ?? 'user'
  const requiredVariables: string[] = problem.slots?.[slotName]?.requiredVariables ?? []
  return {
    files: candidates.filter((rel) => existsSync(`${PROBLEMS_DIR}${id}/v${version}/${rel}`)),
    slot: { name: slotName, requiredVariables },
  }
}

function listProblems() {
  const releases: Record<string, number> = readJson(RELEASES_FILE)
  const ids = readdirSync(PROBLEMS_DIR)
    .filter((name) => /^\d{3}$/.test(name) && statSync(`${PROBLEMS_DIR}${name}`).isDirectory())
    .sort()
  return ids.map((id) => {
    const versions = readdirSync(`${PROBLEMS_DIR}${id}`)
      .filter((name) => /^v[1-9]\d*$/.test(name))
      .map((name) => Number(name.slice(1)))
      .sort((a, b) => a - b)
    return {
      id,
      released: releases[id] ?? null,
      versions: versions.map((version) => {
        const info = versionFiles(id, version)
        return { version, published: releases[id] === version, files: info.files, slot: info.slot }
      }),
    }
  })
}

function computeHash(id: string, version: number): string {
  const base = `${id}/v${version}/`
  const keys = versionFiles(id, version).files.map((rel) => base + rel).sort()
  const digest = createHash('sha256')
  for (const key of keys) {
    const bytes = readFileSync(`${PROBLEMS_DIR}${key}`)
    digest.update(`${key}\n${bytes.length}\n`, 'utf8')
    digest.update(bytes)
  }
  return digest.digest('hex')
}

function writeHash(id: string, version: number): string {
  const hash = computeHash(id, version)
  const hashes: Record<string, Record<string, string>> = readJson(HASHES_FILE)
  hashes[id] = { ...(hashes[id] ?? {}), [String(version)]: hash }
  const sorted: Record<string, Record<string, string>> = {}
  for (const problemId of Object.keys(hashes).sort()) {
    sorted[problemId] = {}
    for (const ver of Object.keys(hashes[problemId]).sort((a, b) => Number(a) - Number(b))) {
      sorted[problemId][ver] = hashes[problemId][ver]
    }
  }
  writeFileSync(HASHES_FILE, `${JSON.stringify(sorted, null, 2)}\n`)
  return hash
}

// 与后端规则对齐的最小检查；完整校验由后端 ProblemCatalog 与其测试负责。
function validateContent(rel: string, content: string): string | null {
  let parsed: Json
  try {
    parsed = JSON.parse(content)
  } catch (error) {
    return `JSON 格式错误：${(error as Error).message}`
  }
  const match = EDITABLE.exec(rel)
  if (!match || !match[3].startsWith('i18n/')) return null
  const [, id, version] = match
  if (typeof parsed.title !== 'string' || !parsed.title.trim()) return 'title 不能为空'
  if (typeof parsed.description !== 'string' || !parsed.description.trim()) return 'description 不能为空'
  const { slot } = versionFiles(id, Number(version))
  const template = parsed.defaultSlots?.[slot.name]
  if (typeof template !== 'string' || !template.trim()) return `defaultSlots.${slot.name} 不能为空`
  const placeholders = new Set([...template.matchAll(VARIABLE)].map((m) => m[1]))
  const required = new Set(slot.requiredVariables)
  const same = placeholders.size === required.size && [...required].every((name) => placeholders.has(name))
  if (!same) {
    return `模板变量必须与 requiredVariables 完全一致：需要 ${[...required].map((n) => `{{${n}}}`).join('、') || '（无）'}`
  }
  return null
}

function send(res: ServerResponse, status: number, body: unknown) {
  res.statusCode = status
  res.setHeader('content-type', 'application/json; charset=utf-8')
  res.end(JSON.stringify(body))
}

function readBody(req: IncomingMessage): Promise<string> {
  return new Promise((resolve, reject) => {
    let size = 0
    const chunks: Buffer[] = []
    req.on('data', (chunk: Buffer) => {
      size += chunk.length
      if (size > MAX_BODY_BYTES) {
        reject(new Error('请求体过大'))
        req.destroy()
        return
      }
      chunks.push(chunk)
    })
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')))
    req.on('error', reject)
  })
}

export default function contentEditor(): Plugin {
  return {
    name: 'prompt-practice-content-editor',
    apply: 'serve',
    configureServer(server) {
      server.middlewares.use('/__content', async (req, res) => {
        try {
          // 拒绝来自其他网页的跨站请求（开发服务器只绑定 127.0.0.1）。
          const origin = req.headers.origin
          if (origin && origin !== `http://${req.headers.host}`) {
            send(res, 403, { error: '拒绝跨站请求' })
            return
          }
          const url = new URL(req.url ?? '/', 'http://localhost')

          if (req.method === 'GET' && url.pathname === '/list') {
            send(res, 200, { problems: listProblems() })
            return
          }

          if (req.method === 'GET' && url.pathname === '/file') {
            const rel = url.searchParams.get('path') ?? ''
            if (!EDITABLE.test(rel)) {
              send(res, 400, { error: '不是可编辑的题目文件' })
              return
            }
            send(res, 200, { path: rel, content: readFileSync(`${PROBLEMS_DIR}${rel}`, 'utf8') })
            return
          }

          if (req.method === 'PUT' && url.pathname === '/file') {
            const body = JSON.parse(await readBody(req)) as { path?: string; content?: string; confirmPublished?: boolean }
            const rel = body.path ?? ''
            const match = EDITABLE.exec(rel)
            if (!match || typeof body.content !== 'string') {
              send(res, 400, { error: '不是可编辑的题目文件' })
              return
            }
            const absolute = `${PROBLEMS_DIR}${rel}`
            if (!existsSync(absolute)) {
              send(res, 400, { error: '只能修改已有文件，不能新建' })
              return
            }
            const [, id, versionText] = match
            const version = Number(versionText)
            const releases: Record<string, number> = readJson(RELEASES_FILE)
            if (releases[id] === version && body.confirmPublished !== true) {
              send(res, 409, { error: '这是已发布版本，保存会改变线上内容。请先确认。', published: true })
              return
            }
            const problemError = validateContent(rel, body.content)
            if (problemError) {
              send(res, 400, { error: problemError })
              return
            }
            writeFileSync(absolute, body.content)
            const hash = writeHash(id, version)
            send(res, 200, { ok: true, path: rel, hash, published: releases[id] === version })
            return
          }

          send(res, 404, { error: '未知接口' })
        } catch (error) {
          send(res, 500, { error: (error as Error).message })
        }
      })
    },
  }
}
