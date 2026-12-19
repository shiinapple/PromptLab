/** 账号相关的平台 API：登录、注册、会话、草稿读写。 */
import { getJson as getJsonPublic, post, refreshCsrf, send, useLocalCsrf } from './api'
import type { Locale } from '../i18n/locale'

export type Profile = { userId: string; email: string; emailVerified: boolean; displayName?: string | null }
export type DraftSlots = Record<string, string>
export type Draft = {
  problemId: string
  version: number
  caseId: string
  slots: DraftSlots
  revision: number
  updatedAt: string
}
export type HistoryItem = {
  runId: string
  problemId: string
  version: number
  caseId: string
  mode: 'D0' | 'DIRECT'
  status: 'PENDING' | 'COMPLETED' | 'FAILED' | 'CANCELED' | 'EXPIRED'
  verdict: 'PASSED' | 'FORMAT_ERROR' | 'WRONG_ANSWER' | null
  createdAt: string
  expiresAt: string
  finishedAt: string | null
  submissionId: string | null
  submittedAt: string | null
}
export type Page<T> = { items: T[]; nextCursor: string | null }
export type Submission = { submissionId: string; runId: string; submittedAt: string }

/** local-practice 模式下 /api/practice/session 返回 200；账号模式会被会话拦截并返回 401。 */
export async function detectAccountMode(): Promise<boolean> {
  const response = await fetch('/api/practice/session')
  if (response.status === 200) {
    useLocalCsrf()
    return false
  }
  return true
}

export const me = () => getJsonPublic<Profile>('/api/me')

/** 账号资料：昵称留空表示清除；改密码会让其他设备下线；改邮箱需要当前密码，并重置验证状态。 */
export const updateDisplayName = (displayName: string) => send<Profile>('PATCH', '/api/me', { displayName })
export const changePassword = (currentPassword: string, newPassword: string) =>
  post<void>('/api/me/password', { currentPassword, newPassword })
export const changeEmail = (email: string, password: string) => post<Profile>('/api/me/email', { email, password })

export type Settings = { locale: Locale; editorPrefs: Record<string, unknown>; updatedAt: string | null }
export const readSettings = () => getJsonPublic<Settings>('/api/settings')
export const saveLocale = (locale: Locale) => send<Settings>('PATCH', '/api/settings', { locale })

export async function login(email: string, password: string) {
  await post<void>('/api/auth/login', { email, password })
  refreshCsrf()
}

/** 邮箱注册：成功后服务端直接建立会话；启用邮件时同时发送验证邮件（验证不影响使用）。 */
export async function register(email: string, password: string) {
  await post<void>('/api/auth/register', { email, password })
  refreshCsrf()
}

/** 服务端是否启用了邮件（邮箱验证与找回密码）。读取失败时按未启用处理。 */
export const authOptions = () => getJsonPublic<{ mail: boolean }>('/api/auth/options').catch(() => ({ mail: false }))
export const verifyEmail = (token: string) => post<void>('/api/auth/email/verify', { token })
export const resendVerification = () => post<void>('/api/auth/email/resend', {})
/** 无论邮箱是否注册都返回成功，避免泄露注册情况。 */
export const forgotPassword = (email: string) => post<void>('/api/auth/password/forgot', { email })

/** 重置成功后服务端会撤销该账号所有会话，需要重新登录。 */
export async function resetPassword(token: string, password: string) {
  await post<void>('/api/auth/password/reset', { token, password })
  refreshCsrf()
}

export async function logout() {
  await post<void>('/api/auth/logout', {})
  refreshCsrf()
}

export const readDraft = (problemId: string, version: number) =>
  getJsonPublic<{ draft: Draft | null; revision: number }>(`/api/problems/${encodeURIComponent(problemId)}/draft?version=${version}`)

export const clearDraft = (id: string, version: number, revision: number) =>
  send<{ revision: number }>('DELETE', `/api/problems/${encodeURIComponent(id)}/draft`, { version, revision })

export function writeDraft(problemId: string, body: { version: number; caseId: string; slots: DraftSlots; revision: number }) {
  return send<{ draft: Draft }>('PUT', `/api/problems/${encodeURIComponent(problemId)}/draft`, body)
}

export function readHistory(problemId: string, cursor?: string | null) {
  const params = new URLSearchParams({ limit: '20' })
  if (cursor) params.set('cursor', cursor)
  return getJsonPublic<Page<HistoryItem>>(`/api/problems/${encodeURIComponent(problemId)}/runs?${params}`)
}

export function readArchive(cursor?: string | null) {
  const params = new URLSearchParams({ limit: '20' })
  if (cursor) params.set('cursor', cursor)
  return getJsonPublic<Page<HistoryItem>>(`/api/submissions?${params}`)
}

export const archiveRun = (runId: string) => post<Submission>('/api/submissions', { runId })
export const unarchive = (submissionId: string) => send<void>('DELETE', `/api/submissions/${encodeURIComponent(submissionId)}`)

/** D20：确认后立即删除账户及关联数据，服务端同时撤销会话；不提供撤回。 */
export async function deleteAccount() {
  await post<void>('/api/account/deletion', {})
  refreshCsrf()
}
