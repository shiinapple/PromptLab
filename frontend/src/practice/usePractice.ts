/** 练习页的总编排：加载题目与草稿、选择用例、创建运行（直连 / 手动 / 运行全部用例）、账号状态与进度。 */
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { ApiError, errorMessage, authListeners, refreshCsrf, createRun, submitResult, readProblem, readProblems, readRun, readProgress, type ProblemCase, type ProblemProgress, type Problem, type ProblemSummary, type Run, type RunMode } from './api'
import { detectAccountMode, logout as endSession, me, readDraft, clearDraft, readSettings, saveLocale, writeDraft, type Profile } from './account'
import { makeRequest } from './d0'
import { assembleMessages } from './messages'
import { editableSlot } from './slot'
import { previewError } from './labels'
import { useFeedback, type FeedbackMessage } from './useFeedback'
import { useDirectRun } from './useDirectRun'
import { useManualRun } from './useManualRun'
import { useConnection } from '../model/useConnection'
import { validModel } from '../model/connection'
import { parseOutputs, runCommand, type ManualRequest } from './manualCommand'
import { getLocale, setLocale, t, urlPinsLocale, type Locale } from '../i18n/locale'

/** 草稿在服务端的冲突信息：保留本地文本，等待用户选择采用哪一方。 */
export type DraftConflict = { problemId: string; version: number; caseId: string; text: string; serverRevision: number }

/** 一次练习：读题、编辑草稿、冻结运行，再交给直连或手动流程。 */
export type BatchItem = {
  caseId: string
  state: 'waiting' | 'running' | 'pending' | 'done' | 'failed' | 'skipped'
  runId?: string
  verdict?: Run['verdict']
  score?: number
}

export function usePractice() {
  const model = useConnection()
  const feedback = useFeedback()
  const problems = ref<ProblemSummary[]>([])
  // 'list' 为题库首页，'problem' 为做题页；URL 里有 problem / run 参数时直接进入做题页。
  const view = ref<'list' | 'problem'>('list')
  const problem = ref<Problem>()
  const runCase = ref<ProblemCase>()
  const runGrading = computed(() => runCase.value?.grading)
  const runCheckNames = computed(() => runCase.value?.checks ?? [])
  const runReferenceNames = computed(() => runCase.value?.references ?? [])
  // local-practice 模式的草稿只保存在内存中；账号模式使用服务端草稿。
  const drafts = new Map<string, string>()
  const run = ref<Run>()
  const prompt = ref('')
  const loading = ref(false)
  const settingsOpen = ref(false)
  const mode = ref<RunMode>(model.ready() ? 'DIRECT' : 'D0')
  const snapshotDraft = ref<string>()
  const direct = useDirectRun(run, feedback.errorText, model.store, model.transport, problem)
  const manual = useManualRun(run, feedback, model.guardKey, problem)
  // 同一份意图重试时复用幂等键，避免网络抖动创建出两条运行。
  let retry: { body: string; key: string } | undefined

  // 账号模式状态
  const accountMode = ref(false)
  const profile = ref<Profile>()
  const authRequired = ref(false)
  const conflict = ref<DraftConflict>()
  const draftSaving = ref(false)
  const historyRevision = ref(0)
  const progress = ref<ProblemProgress[]>([])
  // 一次“运行全部用例”的逐个结果；只在当前页面保留。
  const batch = ref<BatchItem[]>()
  // 手动运行全部用例：每个用例一条待判题运行；用户在自己的终端里跑命令，再把全部输出粘贴回来一次判题。
  const manualBatch = ref<ManualRequest[]>()
  const manualPasted = ref('')
  const manualError = ref<string | null>(null)
  const manualCommand = computed(() => (manualBatch.value ? runCommand(manualBatch.value) : ''))
  let batchStopped = false
  const batchSignature = ref('')
  const signature = () => JSON.stringify([problem.value?.problemId,problem.value?.version,prompt.value,model.connection.value])
  const canRetryBatch = computed(() => mode.value === 'DIRECT' && !feedback.busy.value && !direct.pending.value
    && batchSignature.value === signature() && !!batch.value?.some(item => item.state === 'failed' || item.state === 'skipped'))
  function retryBatch() {
    if (canRetryBatch.value) return executeBatch(true)
  }
  // Ignore requests started before logout, including a logout in another tab.
  let sessionRevision = 0
  const revisions = new Map<string, number>()
  const saved = new Map<string, string>()
  let saveTimer: ReturnType<typeof setTimeout> | undefined
  let pendingSave: (() => Promise<void>) | undefined

  const selectedCaseId = ref<string>()
  const publicCase = computed(() => problem.value?.cases.find(item => item.caseId === selectedCaseId.value))
  const historical = computed(() => !!problem.value && problem.value.version < problem.value.publishedVersion)
  const slot = computed(() => problem.value && editableSlot(problem.value))
  const preview = computed(() => {
    if (!problem.value || !publicCase.value || !slot.value) return {}
    try {
      const slots = { [slot.value.name]: prompt.value }
      return { messages: assembleMessages(problem.value, slots, publicCase.value.variables) }
    } catch (err) {
      return { error: previewError((err as Error).message, slot.value.requiredVariables) }
    }
  })

  function restoreTemplate() {
    if (problem.value && slot.value) prompt.value = problem.value.defaultSlots[slot.value.name]
  }
  const requestJson = computed(() => {
    const current = run.value
    if (!current) return ''
    const request = current.mode === 'D0' ? makeRequest(current.messages)
      : direct.request.value ?? { messages: current.messages }
    return JSON.stringify(request, null, 2)
  })

  function setMode(value: RunMode) {
    mode.value = value
    feedback.clear()
  }

  const keyOf = (id: string, version: number) => `${id}/${version}`

  /** 在账号模式下，把服务端草稿（或题目默认值）放进编辑框，并记下 revision。 */
  async function applyServerDraft(data: Problem, caseId: string, session: number) {
    const key = keyOf(data.problemId, data.version)
    const name = editableSlot(data).name
    const { draft, revision } = await readDraft(data.problemId, data.version)
    if (session !== sessionRevision || problem.value?.problemId !== data.problemId) return
    revisions.set(key, revision ?? draft?.revision ?? 0)
    const text = draft?.slots[name] ?? data.defaultSlots[name]
    prompt.value = text
    saved.set(key, text)
    return { caseId: draft?.caseId ?? caseId }
  }

  async function displayProblem(data: Problem, session: number, caseId?: string) {
    if (session !== sessionRevision) return
    await flushDraft()
    if (session !== sessionRevision) return
    if (problem.value) drafts.set(keyOf(problem.value.problemId, problem.value.version), prompt.value)
    problem.value = data
    selectedCaseId.value = caseId ?? data.cases[0]?.caseId
    conflict.value = undefined
    if (accountMode.value) {
      const restored = await applyServerDraft(data, selectedCaseId.value, session)
      if (restored) selectedCaseId.value = caseId ?? restored.caseId
      return
    }
    prompt.value = drafts.get(keyOf(data.problemId, data.version)) ?? data.defaultSlots[editableSlot(data).name]
  }

  /** 把尚未发出的草稿立即写入服务端，切换题目前调用。 */
  async function flushDraft() {
    if (saveTimer !== undefined) {
      clearTimeout(saveTimer)
      saveTimer = undefined
      await pendingSave?.()
      pendingSave = undefined
    }
  }

  async function discardDraft() {
    const session = sessionRevision
    const target = problem.value
    if (!target || draftSaving.value || feedback.busy.value || !accountMode.value) return
    if (!window.confirm(t('清空本题当前版本的草稿？历史记录和归档会保留。','Clear this version’s draft? History and archives will remain.'))) return
    clearTimeout(saveTimer)
    saveTimer = undefined
    pendingSave = undefined
    const key = keyOf(target.problemId,target.version)
    await feedback.action(async () => {
      const result = await clearDraft(target.problemId,target.version,revisions.get(key) ?? 0)
      if (session !== sessionRevision) return
      revisions.set(key,result.revision)
      const original = target.defaultSlots[editableSlot(target).name]
      saved.set(key,original)
      drafts.delete(key)
      if (problem.value === target) {
        prompt.value = original
        conflict.value = undefined
        feedback.noticeText.value = () => t('草稿已清空。','Draft cleared.')
      }
    })
  }

  function scheduleSave() {
    if (!accountMode.value || !problem.value || !selectedCaseId.value) return
    const target = problem.value
    const caseId = selectedCaseId.value
    const text = prompt.value
    if (saved.get(keyOf(target.problemId, target.version)) === text) return
    if (saveTimer !== undefined) clearTimeout(saveTimer)
    const save = () => saveDraft(target, caseId, text)
    pendingSave = save
    saveTimer = setTimeout(() => {
      saveTimer = undefined
      void save()
    }, 600)
  }

  async function saveDraft(target: Problem, caseId: string, text: string) {
    const session = sessionRevision
    const key = keyOf(target.problemId, target.version)
    if (saved.get(key) === text) return
    const name = editableSlot(target).name
    draftSaving.value = true
    try {
      const { draft } = await writeDraft(target.problemId, {
        version: target.version, caseId, slots: { [name]: text }, revision: revisions.get(key) ?? 0,
      })
      if (session !== sessionRevision) return
      revisions.set(key, draft.revision)
      saved.set(key, text)
      if (conflict.value?.problemId === target.problemId && conflict.value.version === target.version) conflict.value = undefined
    } catch (err) {
      if (session !== sessionRevision) return
      if (err instanceof ApiError && err.code === 'DRAFT_REVISION_CONFLICT') {
        conflict.value = { problemId: target.problemId, version: target.version, caseId, text,
          serverRevision: Number(err.details.serverRevision ?? 0) }
      } else {
        feedback.errorText.value = () => errorMessage(err)
      }
    } finally {
      draftSaving.value = false
    }
  }

  /** 冲突时采用服务端版本，丢弃本地编辑。 */
  async function useServerDraft() {
    const session = sessionRevision
    const current = conflict.value
    if (!current || !problem.value) return
    await feedback.action(async () => {
      const { draft, revision } = await readDraft(current.problemId, current.version)
      if (session !== sessionRevision) return
      const key = keyOf(current.problemId, current.version)
      revisions.set(key, revision ?? draft?.revision ?? 0)
      if (problem.value?.problemId === current.problemId && problem.value.version === current.version) {
        prompt.value = draft?.slots[editableSlot(problem.value).name] ?? problem.value.defaultSlots[editableSlot(problem.value).name]
        saved.set(key, prompt.value)
      }
      conflict.value = undefined
      feedback.noticeText.value = () => t('已采用服务器上的草稿。', 'Loaded the server draft.')
    })
  }

  /** 冲突时以本地编辑覆盖服务端版本。 */
  async function overwriteDraft() {
    const current = conflict.value
    if (!current || !problem.value) return
    revisions.set(keyOf(current.problemId, current.version), current.serverRevision)
    saved.delete(keyOf(current.problemId, current.version))
    conflict.value = undefined
    await feedback.action(async () => {
      if (problem.value) await saveDraft(problem.value, current.caseId, current.text)
      if (!conflict.value) feedback.noticeText.value = () => t('已用本地编辑覆盖草稿。', 'Overwrote the server draft.')
    })
  }

  /** 旧版本草稿复制到当前版本，由用户点击触发。 */
  async function copyDraftToCurrent() {
    const session = sessionRevision
    if (!problem.value || !historical.value) return
    const text = prompt.value
    await feedback.action(async () => {
      const current = await readProblem(problem.value!.problemId, getLocale())
      await displayProblem(current, session)
      if (session !== sessionRevision) return
      prompt.value = text
      await flushDraft()
      feedback.noticeText.value = () => t('已复制到当前版本。', 'Copied to the current version.')
    })
  }

  watch(prompt, () => {
    if (accountMode.value) scheduleSave()
  })

  // 运行状态变化（判题、直连完成）后刷新历史列表。
  watch(() => run.value?.status, () => {
    historyRevision.value++
  })

  async function load() {
    const session = sessionRevision
    loading.value = true
    feedback.errorText.value = undefined
    try {
      const url = new URL(location.href)
      const runId = url.searchParams.get('run')
      const [list, restored] = await Promise.all([readProblems(getLocale()), runId ? readRun(runId) : undefined])
      if (session !== sessionRevision) return
      problems.value = list.items
      const id = restored?.problemId ?? url.searchParams.get('problem')
      if (!id) {
        view.value = 'list'
        return
      }
      const data = await readProblem(id, getLocale(), restored?.version)
      view.value = 'problem'
      await displayProblem(data, session, restored?.caseId)
      if (session !== sessionRevision) return
      if (restored) {
        run.value = restored
        runCase.value = data.cases.find(item => item.caseId === restored.caseId)
        mode.value = restored.mode
      }
    } catch (err) {
      if (!authRequired.value) feedback.errorText.value = () => errorMessage(err)
    } finally {
      loading.value = false
    }
  }

  /** 从历史列表打开一次运行，并切换到它的题目版本。 */
  async function openRun(runId: string) {
    const session = sessionRevision
    if (loading.value) return
    loading.value = true
    feedback.clear()
    try {
      const restored = await readRun(runId)
      const data = await readProblem(restored.problemId, getLocale(), restored.version)
      await displayProblem(data, session, restored.caseId)
      if (session !== sessionRevision) return
      view.value = 'problem'
      run.value = restored
      runCase.value = data.cases.find(item => item.caseId === restored.caseId)
      mode.value = restored.mode
      const url = new URL(location.href)
      url.searchParams.set('run', restored.runId)
      url.searchParams.set('problem', restored.problemId)
      history.replaceState(null, '', url)
    } catch (err) {
      feedback.errorText.value = () => errorMessage(err)
    } finally {
      loading.value = false
    }
  }

  function setProblemUrl(id: string) {
    const url = new URL(location.href)
    url.searchParams.set('problem', id)
    url.searchParams.delete('run')
    history.replaceState(null, '', url)
  }

  async function selectProblem(id: string) {
    const session = sessionRevision
    if (loading.value) return
    if (id === problem.value?.problemId && !historical.value) {
      view.value = 'problem'
      setProblemUrl(id)
      return
    }
    loading.value = true
    feedback.clear()
    try {
      await displayProblem(await readProblem(id, getLocale()), session)
      if (session !== sessionRevision) return
      batch.value = undefined
      manualBatch.value = undefined
      view.value = 'problem'
      setProblemUrl(id)
    } catch (err) {
      feedback.errorText.value = () => errorMessage(err)
    } finally {
      loading.value = false
    }
  }

  /** 返回题库首页；草稿已保存，不影响题目内容。 */
  function showList() {
    if (loading.value) return
    feedback.clear()
    view.value = 'list'
    const url = new URL(location.href)
    url.searchParams.delete('problem')
    url.searchParams.delete('run')
    history.replaceState(null, '', url)
  }

  function selectCase(id: string) {
    if (loading.value || !problem.value?.cases.some(item => item.caseId === id)) return
    selectedCaseId.value = id
    scheduleSave()
  }

  async function freezeRun(selected: Problem, caseId: string, text: string, selectedMode: RunMode) {
    model.guardKey(text)
    const body = JSON.stringify([selected.problemId, selected.version, caseId, text, selectedMode])
    if (retry?.body !== body) retry = { body, key: crypto.randomUUID() }
    const session = sessionRevision
    const frozen = await createRun(selected, caseId, text, selectedMode, retry.key)
    if (session !== sessionRevision) throw new Error('Session changed')
    retry = undefined
    run.value = frozen
    runCase.value = selected.cases.find(item => item.caseId === frozen.caseId)
    snapshotDraft.value = text
    manual.reset()
    direct.reset()
    const url = new URL(location.href)
    if (problem.value?.problemId === frozen.problemId) {
      url.searchParams.set('run', frozen.runId)
      url.searchParams.set('problem', frozen.problemId)
    }
    history.replaceState(null, '', url)
    historyRevision.value++
    return frozen
  }

  async function freeze() {
    if (loading.value || historical.value || !problem.value || !publicCase.value || !preview.value.messages || feedback.busy.value) return
    // await 之后页面状态可能已经变了，先把本次要用的值固定下来。
    const selected = problem.value
    const caseId = publicCase.value.caseId
    const text = prompt.value
    const selectedMode = mode.value
    const profile = model.connection.value
    if (selectedMode === 'DIRECT' && (!profile || !validModel(profile.model) || settingsOpen.value)) return
    await feedback.action(async () => {
      const frozen = await freezeRun(selected, caseId, text, selectedMode)
      if (selectedMode === 'DIRECT' && profile && frozen.status === 'PENDING') {
        await direct.start(frozen, profile)
      }
    })
  }

  async function copyText(text: string, success: FeedbackMessage) {
    await feedback.action(async () => {
      model.guardKey(text)
      await navigator.clipboard.writeText(text)
      feedback.noticeText.value = success
    })
  }

  function download() {
    if (!run.value) return
    try {
      model.guardKey(requestJson.value)
    } catch (err) {
      feedback.errorText.value = () => errorMessage(err)
      return
    }
    const url = URL.createObjectURL(new Blob([requestJson.value], { type: 'application/json' }))
    const link = document.createElement('a')
    link.href = url
    link.download = `request-${run.value.caseId}-${run.value.runId}.json`
    link.click()
    setTimeout(() => URL.revokeObjectURL(url), 1000)
  }

  /** 账号模式下以服务端保存的语言为准；URL 参数只影响本次加载，不被覆盖。 */
  async function syncServerLocale() {
    if (urlPinsLocale(location.search)) return
    const settings = await readSettings().catch(() => undefined)
    if (settings) setLocale(settings.locale)
  }

  /** 切换语言：界面立即更新；已登录时保存偏好，保存失败只提示、不回滚。 */
  async function changeLocale(next: Locale) {
    if (next === getLocale()) return
    setLocale(next)
    if (accountMode.value && profile.value) {
      try {
        await saveLocale(next)
      } catch {
        feedback.errorText.value = () => t('语言已切换，但偏好保存失败，请稍后重试。', 'Language switched, but saving the preference failed. Try again later.')
      }
    }
    await refreshDisplay(next)
  }

  /** 只替换题目与题库列表的展示文本，不触碰草稿、选中用例与运行快照。 */
  async function refreshDisplay(next: Locale) {
    const current = problem.value
    if (!current) return
    try {
      const [list, data] = await Promise.all([readProblems(next), readProblem(current.problemId, next, current.version)])
      if (getLocale() !== next || problem.value?.problemId !== current.problemId || problem.value.version !== current.version) return
      problems.value = list.items
      problem.value = { ...problem.value, title: data.title, description: data.description, i18n: data.i18n, cases: data.cases }
    } catch (err) {
      feedback.errorText.value = () => errorMessage(err)
    }
  }

  /** 账号模式的登录成功后调用：读取身份并重新加载题目与草稿。 */
  async function signedIn() {
    authRequired.value = false
    profile.value = await me().catch(() => undefined)
    await syncServerLocale()
    await load()
  }

  /** 清空账号相关的前端状态，回到登录态。 */
  let channel: BroadcastChannel | undefined
  watch(() => profile.value?.userId, owner => {
    model.store.selectAccount(owner ?? null)
    model.syncConnection()
    mode.value = model.ready() ? 'DIRECT' : 'D0'
  }, { flush: 'sync' })

  function clearAccountState(notify = true) {
    sessionRevision++
    refreshCsrf()
    feedback.clear()
    if (notify && profile.value) channel?.postMessage(profile.value.userId)
    batchStopped = true
    direct.stop()
    direct.reset()
    manual.reset()
    clearTimeout(saveTimer)
    pendingSave = undefined
    saveTimer = undefined
    drafts.clear()
    manualBatch.value = undefined
    manualPasted.value = ''
    manualError.value = null
    runCase.value = undefined
    batchSignature.value = ''
    settingsOpen.value = false
    snapshotDraft.value = undefined
    retry = undefined
    profile.value = undefined
    authRequired.value = true
    problem.value = undefined
    run.value = undefined
    prompt.value = ''
    conflict.value = undefined
    progress.value = []
    batch.value = undefined
    saved.clear()
    revisions.clear()
  }

  async function signOut() {
    await feedback.action(async () => {
      await flushDraft().catch(() => undefined)
      await endSession().catch(() => undefined)
      clearAccountState()
    })
  }

  /** 账号已被服务端删除（会话已撤销），不再调用退出接口，只清理本地状态。 */
  function accountDeleted() {
    clearAccountState()
  }

  const onAuthRequired = () => {
    if (!accountMode.value) return
    clearAccountState(false)
    loading.value = false
  }

  onMounted(async () => {
    authListeners.add(onAuthRequired)
    if (typeof BroadcastChannel !== 'undefined') {
      channel = new BroadcastChannel('promptlab-logout')
      channel.onmessage = event => {
        if (profile.value && event.data === profile.value.userId) clearAccountState(false)
      }
    }
    accountMode.value = await detectAccountMode().catch(() => false)
    if (!accountMode.value) {
      model.store.selectAccount('local-practice')
      model.syncConnection()
      mode.value = model.ready() ? 'DIRECT' : 'D0'
      void load()
      return
    }
    profile.value = await me().catch(() => undefined)
    if (profile.value) {
      await syncServerLocale()
      void load()
    } else {
      authRequired.value = true
    }
  })

  async function loadProgress() {
    if (!accountMode.value || !profile.value) return
    const owner = profile.value.userId
    const result = await readProgress().catch(() => null)
    if (result && owner === profile.value?.userId) progress.value = result.items
  }

  watch([historyRevision, () => run.value?.status, () => profile.value?.userId], () => { void loadProgress() })

  /** 用同一个 Prompt 依次直连运行当前题目的全部公开用例。每个用例都会单独调用一次模型。 */
  function runAllCases() { return executeBatch(false) }

  async function executeBatch(resume: boolean) {
    if (loading.value || historical.value || !problem.value || !preview.value.messages || feedback.busy.value) return
    const selected = problem.value
    const text = prompt.value
    const profileNow = model.connection.value
    if (mode.value === 'D0') return createManualBatch(selected, text)
    if (mode.value !== 'DIRECT' || !profileNow || !validModel(profileNow.model) || settingsOpen.value) return
    batchStopped = false
    batchSignature.value = signature()
    if (!resume) batch.value = selected.cases.map(item => ({ caseId: item.caseId, state: 'waiting' }))
    await feedback.action(async () => {
      for (const [index, item] of selected.cases.entries()) {
        if (batchStopped || problem.value !== selected) break
        if (resume && batch.value?.[index]?.state === 'done') continue
        update(index, { state: 'running' })
        selectedCaseId.value = item.caseId
        const frozen = await freezeRun(selected, item.caseId, text, 'DIRECT')
        if (frozen.status === 'PENDING') await direct.start(frozen, profileNow)
        const done = run.value
        update(index, {
          runId: frozen.runId,
          state: done?.status === 'COMPLETED' ? 'done' : 'failed',
          verdict: done?.verdict ?? undefined,
          score: done?.score ?? undefined,
        })
        if (direct.pending.value || done?.status === 'CANCELED') break
      }
    })
    batch.value = batch.value?.map(item => item.state === 'running' ? { ...item, state: 'failed' } : item.state === 'waiting' ? { ...item, state: 'skipped' } : item)
  }

  /** 手动：为每个公开用例各冻结一条 D0 运行，生成一条终端命令；输出由用户粘贴回来后再判题。 */
  async function createManualBatch(selected: Problem, text: string) {
    batchSignature.value = ''
    manualBatch.value = undefined
    manualPasted.value = ''
    manualError.value = null
    batch.value = selected.cases.map(item => ({ caseId: item.caseId, state: 'waiting' }))
    await feedback.action(async () => {
      const requests: ManualRequest[] = []
      for (const [index, item] of selected.cases.entries()) {
        selectedCaseId.value = item.caseId
        const frozen = await freezeRun(selected, item.caseId, text, 'D0')
        requests.push({ caseId: item.caseId, runId: frozen.runId, request: makeRequest(frozen.messages) })
        update(index, { runId: frozen.runId, state: 'pending' })
      }
      manualBatch.value = requests
      feedback.noticeText.value = () => t(`已建立 ${requests.length} 个用例的运行，复制命令到终端运行。`,
        `Created runs for ${requests.length} cases. Copy the command into your terminal.`)
    })
  }

  /** 粘贴的是终端打印的 JSON：按 runId 逐个提交判题，结果回填批次。 */
  async function gradeManualBatch() {
    const requests = manualBatch.value
    if (!requests || feedback.busy.value) return
    manualError.value = null
    let outputs: Map<string, string>
    try {
      outputs = parseOutputs(manualPasted.value, requests.map(item => item.runId))
      for (const output of outputs.values()) model.guardKey(output)
    } catch (err) {
      manualError.value = (err as Error).message
      return
    }
    await feedback.action(async () => {
      for (const item of requests) {
        const index = batch.value?.findIndex(row => row.runId === item.runId) ?? -1
        if (index < 0) return
        if (!outputs.has(item.runId)) {
          update(index, {state:'failed'})
          continue
        }
        if (batch.value?.[index]?.state === 'done') continue
        const frozen = await readRun(item.runId)
        if (requests !== manualBatch.value) return
        const graded = await submitResult(frozen, { status: 'COMPLETED', rawOutput: outputs.get(item.runId)! }, problem.value)
        if (requests !== manualBatch.value) return
        run.value = graded
        runCase.value = problem.value?.cases.find(entry => entry.caseId === graded.caseId)
        update(index, { state: 'done', verdict: graded.verdict ?? undefined, score: graded.score ?? undefined })
      }
      const incomplete = requests.filter(item=>!outputs.has(item.runId))
      manualBatch.value = incomplete.length ? incomplete : undefined
      if (incomplete.length) manualError.value = t('已保存成功的结果。请复制更新后的命令，只重试失败用例。','Saved successful results. Copy the updated command to retry only failed cases.')
      manualPasted.value = ''
      historyRevision.value++
    })
  }

  function update(index: number, change: Partial<BatchItem>) {
    if (!batch.value) return
    batch.value = batch.value.map((item, at) => at === index ? { ...item, ...change } : item)
  }

  // A failed platform save must never cause a second paid call for the same completed case.
  watch(() => run.value?.status, status => {
    const current = run.value
    if (!current || status !== 'COMPLETED') return
    const index = batch.value?.findIndex(row => row.runId === current.runId) ?? -1
    if (index >= 0) update(index,{state:'done',score:current.score ?? undefined,verdict:current.verdict ?? undefined})
  })

  function stopBatch() {
    batchStopped = true
    direct.stop()
  }

  onUnmounted(() => {
    channel?.close()
    authListeners.delete(onAuthRequired)
    if (saveTimer !== undefined) clearTimeout(saveTimer)
  })

  return {
    model, feedback, direct, manual,
    problems, view, problem, historical, publicCase, run, runGrading, runCheckNames, runReferenceNames, slot, prompt, restoreTemplate, preview, requestJson, snapshotDraft, mode, loading, settingsOpen,
    accountMode, profile, authRequired, conflict, draftSaving, historyRevision, progress, batch,
    discardDraft, load, selectProblem, showList, selectCase, setMode, freeze, runAllCases, retryBatch, canRetryBatch, stopBatch, copyText, download, manualBatch, manualPasted, manualError, manualCommand, gradeManualBatch,
    openRun, signedIn, signOut, accountDeleted, useServerDraft, overwriteDraft, copyDraftToCurrent, changeLocale,
  }
}
