/** 管理后台 API：题目草稿的读写、校验、发布与导出。仅名单内账号可用，其余返回 403。 */
import { getJson, post, send } from '../practice/api'

export type Files = Record<string, string>
export type AdminProblem = { problemId: string; publishedVersion: number | null; title: string; draftRevision: number | null }
export type AdminDraft = { problemId: string; version: number; files: Files; revision: number; updatedAt: string | null }
export type FixtureOutcome = {
  caseId: string
  fixtureId: string
  expectedVerdict: string
  actualVerdict: string
  expectedFailures: string[]
  actualFailures: string[]
  expectedScore: number | null
  actualScore: number
  ok: boolean
}
export type CheckReport = { version: number; ok: boolean; error: string | null; fixtures: FixtureOutcome[] }

const base = (id: string) => `/api/admin/problems/${encodeURIComponent(id)}`

export const listProblems = () => getJson<{ items: AdminProblem[] }>('/api/admin/problems')
export const readDraft = (id: string) => getJson<AdminDraft>(`${base(id)}/draft`)
export const saveDraft = (id: string, files: Files, revision: number) => send<AdminDraft>('PUT', `${base(id)}/draft`, { files, revision })
export const discardDraft = (id: string) => send<void>('DELETE', `${base(id)}/draft`)
export const checkDraft = (id: string, files: Files) => post<CheckReport>(`${base(id)}/draft/check`, { files })
export const publishDraft = (id: string, revision: number) =>
  post<{ problemId: string; version: number }>(`${base(id)}/draft/publish`, { revision })
export const exportVersion = (id: string, version: number) =>
  getJson<{ files: Files; contentHash: string }>(`${base(id)}/versions/${version}`)

/** 只用于决定是否显示入口：请求失败（含 403）一律视为非管理员。 */
export async function isAdmin() {
  try {
    await listProblems()
    return true
  } catch {
    return false
  }
}
