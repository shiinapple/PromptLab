import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { ApiError, errorMessage, authListeners, createRun, readProblem, readProblems, readRun, type Grading, type Problem, type ProblemSummary, type Run, type RunMode } from './api'
import { detectAccountMode, logout as endSession, me, readDraft, readSettings, saveLocale, writeDraft, type Profile } from './account'
import { makeRequest } from './d0'
import { assembleMessages } from './messages'
import { editableSlot } from './slot'
import { previewError } from './labels'
import { useFeedback, type FeedbackMessage } from './useFeedback'
import { useDirectRun } from './useDirectRun'
import { useManualRun } from './useManualRun'
import { parseOutputs, runCommand } from './manualCommand'
import { summarize, type Batch, type BatchItem } from './batch'
import { useConnection } from '../model/useConnection'
import { validModel, type ConnectionProfile } from '../model/connection'
import { getLocale, setLocale, t, urlPinsLocale, type Locale } from '../i18n/locale'

/** 草稿在服务端的冲突信息：保留本地文本，等待用户选择采用哪一方。 */
export type DraftConflict = { problemId: string; version: number; caseId: string; text: string; serverRevision: number }

/** 一次练习：读题、编辑草稿、冻结运行，再交给直连或手动流程。 */
export function usePractice() {
  const model = useConnection()
  const feedback = useFeedback()
  const problems = ref<ProblemSummary[]>([])
  // 'list' 为题库首页，'problem' 为做题页；由 URL 中的 problem / run 参数决定初始视图。
  const view = ref<'list' | 'problem'>('list')
  const problem = ref<Problem>()
  const runGrading = ref<Grading>()
  // local-practice 模式的草稿只保存在内存中；账号模式使用服务端草稿。
  const drafts = new Map<string, string>()
  const run = ref<Run>()
  const prompt = ref('')
  const loading = ref(false)
  const settingsOpen = ref(false)
  const mode = ref<RunMode>(model.ready() ? 'DIRECT' : 'D0')
  const snapshotDraft = ref<string>()
  const direct = useDirectRun(run, feedback.errorText, model.store, model.transport)
  const manual = useManualRun(feedback, model.guardKey)
  // 同一份意图重试时复用幂等键，避免网络抖动创建出两条运行。
  let retry: { body: string; key: string } | undefined
  // 「测试全部用例」的批次（D21）：每个用例一条运行，批次只在前端聚合。
  const batch = ref<Batch>()
  let stopRequested = false

  // 账号模式状态
  const accountMode = ref(false)
  const profile = ref<Profile>()
  const authRequired = ref(false)
  const conflict = ref<DraftConflict>()
  const draftSaving = ref(false)
  const historyRevision = ref(0)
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
  async function applyServerDraft(data: Problem, caseId: string) {
    const key = keyOf(data.problemId, data.version)
    const name = editableSlot(data).name
    const { draft } = await readDraft(data.problemId, data.version)
    revisions.set(key, draft?.revision ?? 0)
    const text = draft?.slots[name] ?? data.defaultSlots[name]
    prompt.value = text
    saved.set(key, text)
    return { caseId: draft?.caseId ?? caseId }
  }

  /**
   * 手动批次的恢复：刷新后按 URL 中的 batch 参数重新读取同一批次的全部运行，保证仍可一次提交；
   * 没有批次记录的待判题运行（如从历史打开）只作为单个用例的批次。
   */
  async function restoreBatch(focus: Run) {
    const ids = (new URL(location.href).searchParams.get('batch') ?? '').split(',').filter(Boolean)
    const members = ids.includes(focus.runId)
      ? await Promise.all(ids.map(id => (id === focus.runId ? Promise.resolve(focus) : readRun(id).catch(() => undefined))))
      : []
    const sameBatch = members.filter((entry): entry is Run => !!entry && entry.problemId === focus.problemId && entry.version === focus.version)
    if (sameBatch.length > 1) {
      batch.value = {
        problemId: focus.problemId, version: focus.version, mode: 'D0',
        items: sameBatch.map((entry): BatchItem => ({ caseId: entry.caseId, runId: entry.runId, run: entry, state: entry.status === 'PENDING' ? 'running' : 'done' })),
      }
      manual.reset()
    } else if (focus.mode === 'D0' && focus.status === 'PENDING') {
      batch.value = {
        problemId: focus.problemId, version: focus.version, mode: 'D0',
        items: [{ caseId: focus.caseId, runId: focus.runId, run: focus, state: 'running' }],
      }
      manual.reset()
    }
  }

  async function displayProblem(data: Problem, caseId = data.cases[0]?.caseId) {
    await flushDraft()
    if (problem.value) drafts.set(keyOf(problem.value.problemId, problem.value.version), prompt.value)
    problem.value = data
    selectedCaseId.value = caseId
    conflict.value = undefined
    if (accountMode.value) {
      const restored = await applyServerDraft(data, caseId)
      selectedCaseId.value = caseId ?? restored.caseId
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
    const key = keyOf(target.problemId, target.version)
    if (saved.get(key) === text) return
    const name = editableSlot(target).name
    draftSaving.value = true
    try {
      const { draft } = await writeDraft(target.problemId, {
        version: target.version, caseId, slots: { [name]: text }, revision: revisions.get(key) ?? 0,
      })
      revisions.set(key, draft.revision)
      saved.set(key, text)
      if (conflict.value?.problemId === target.problemId && conflict.value.version === target.version) conflict.value = undefined
    } catch (err) {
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
    const current = conflict.value
    if (!current || !problem.value) return
    await feedback.action(async () => {
      const { draft } = await readDraft(current.problemId, current.version)
      const key = keyOf(current.problemId, current.version)
      revisions.set(key, draft?.revision ?? 0)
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
    if (!problem.value || !historical.value) return
    const text = prompt.value
    await feedback.action(async () => {
      const current = await readProblem(problem.value!.problemId, getLocale())
      await displayProblem(current)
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
    loading.value = true
    feedback.errorText.value = undefined
    try {
      const url = new URL(location.href)
      const runId = url.searchParams.get('run')
      const [list, restored] = await Promise.all([readProblems(getLocale()), runId ? readRun(runId) : undefined])
      problems.value = list.items
      const id = restored?.problemId ?? url.searchParams.get('problem')
      if (!id) {
        view.value = 'list'
        return
      }
      const data = await readProblem(id, getLocale(), restored?.version)
      view.value = 'problem'
      await displayProblem(data, restored?.caseId)
      if (restored) {
        run.value = restored
        runGrading.value = data.cases.find(item => item.caseId === restored.caseId)?.grading
        mode.value = restored.mode
        await restoreBatch(restored)
      }
    } catch (err) {
      if (!authRequired.value) feedback.errorText.value = () => errorMessage(err)
    } finally {
      loading.value = false
    }
  }

  /** 从历史列表打开一次运行，并切换到它的题目版本。 */
  async function openRun(runId: string) {
    if (loading.value) return
    loading.value = true
    feedback.clear()
    try {
      const restored = await readRun(runId)
      const data = await readProblem(restored.problemId, getLocale(), restored.version)
      await displayProblem(data, restored.caseId)
      view.value = 'problem'
      run.value = restored
      runGrading.value = data.cases.find(item => item.caseId === restored.caseId)?.grading
      mode.value = restored.mode
      await restoreBatch(restored)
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
    if (loading.value) return
    if (id === problem.value?.problemId && !historical.value) {
      view.value = 'problem'
      setProblemUrl(id)
      return
    }
    loading.value = true
    feedback.clear()
    try {
      await displayProblem(await readProblem(id, getLocale()))
      view.value = 'problem'
      setProblemUrl(id)
    } catch (err) {
      feedback.errorText.value = () => errorMessage(err)
    } finally {
      loading.value = false
    }
  }

  /** 返回题库首页；草稿已在服务端或内存中保存，不影响题目内容。 */
  function showList() {
    if (loading.value) return
    feedback.clear()
    view.value = 'list'
    const url = new URL(location.href)
    url.searchParams.delete('problem')
    url.searchParams.delete('run')
    url.searchParams.delete('batch')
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
    const frozen = await createRun(selected, caseId, text, selectedMode, retry.key)
    retry = undefined
    run.value = frozen
    runGrading.value = selected.cases.find(item => item.caseId === frozen.caseId)?.grading
    snapshotDraft.value = text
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

  /** 测试全部公开用例（D21）：每个用例各冻结一条运行，全部处理完才给出汇总。 */
  async function freeze() {
    if (loading.value || historical.value || !problem.value || !publicCase.value || !preview.value.messages || feedback.busy.value) return
    // await 之后页面状态可能已经变了，先把本次要用的值固定下来。
    const selected = problem.value
    const text = prompt.value
    const selectedMode = mode.value
    const profile = model.connection.value
    if (selectedMode === 'DIRECT' && (!profile || !validModel(profile.model) || settingsOpen.value)) return
    // 每个用例的变量都要能组装，否则整批不运行，避免只跑一部分。
    const slotName = editableSlot(selected).name
    for (const item of selected.cases) {
      try {
        assembleMessages(selected, { [slotName]: text }, item.variables)
      } catch (err) {
        feedback.errorText.value = () => previewError((err as Error).message, editableSlot(selected).requiredVariables)
        return
      }
    }
    await feedback.action(async () => {
      stopRequested = false
      batch.value = {
        problemId: selected.problemId, version: selected.version, mode: selectedMode,
        items: selected.cases.map(item => ({ caseId: item.caseId, state: 'waiting' })),
      }
      manual.reset()
      if (selectedMode === 'DIRECT' && profile) {
        await runDirectBatch(selected, text, profile)
      } else {
        await createManualBatch(selected, text)
      }
      focusFirst()
    })
  }

  /** 批次结束后把焦点放回第一个用例，与题目用例顺序一致。 */
  function focusFirst() {
    const first = batch.value?.items.find(item => item.run)
    if (first) focusCase(first.caseId)
  }

  /** 直连：按题目顺序逐个调用。失败的用例记录原因后继续；用户停止或保存失败才中断。 */
  async function runDirectBatch(selected: Problem, text: string, profile: ConnectionProfile) {
    const items = batch.value!.items
    for (const [index, item] of items.entries()) {
      if (stopRequested) {
        skipFrom(items, index)
        break
      }
      item.state = 'running'
      const frozen = await freezeRun(selected, item.caseId, text, 'DIRECT')
      item.runId = frozen.runId
      if (frozen.status === 'PENDING') await direct.start(frozen, profile)
      item.run = run.value
      if (direct.pending.value) {
        item.state = 'unsaved'
        skipFrom(items, index + 1)
        break
      }
      item.state = 'done'
    }
    const summary = summarize(batch.value!)
    feedback.noticeText.value = () => t(
      `测试结束：${summary.total} 个用例，通过 ${summary.passed}，未通过 ${summary.failed}，未完成 ${summary.open}。`,
      `Finished: ${summary.total} cases, ${summary.passed} passed, ${summary.failed} failed, ${summary.open} unfinished.`,
    )
  }

  /** 手动：一次为全部用例建立运行，正文由用户逐个用例粘贴，再一次提交。 */
  async function createManualBatch(selected: Problem, text: string) {
    const items = batch.value!.items
    for (const item of items) {
      item.state = 'running'
      const frozen = await freezeRun(selected, item.caseId, text, 'D0')
      item.runId = frozen.runId
      item.run = frozen
    }
    manual.reset()
    setBatchUrl(items.map(item => item.runId!))
    feedback.noticeText.value = () => t(`已建立 ${items.length} 个用例的运行，可以复制终端命令。`,
      `Created runs for ${items.length} cases. You can export all requests.`)
  }

  function skipFrom(items: BatchItem[], start: number) {
    for (const item of items.slice(start)) if (item.state === 'waiting') item.state = 'skipped'
  }

  /** 用户停止：当前请求中断，之后的用例不再调用模型。 */
  function stopBatch() {
    stopRequested = true
    direct.stop()
  }

  /** 手动批次的运行标识放在 URL 的 batch 参数中（非机密），刷新后可据此恢复全部用例。 */
  function setBatchUrl(runIds: string[]) {
    const url = new URL(location.href)
    if (runIds.length) url.searchParams.set('batch', runIds.join(','))
    else url.searchParams.delete('batch')
    history.replaceState(null, '', url)
  }

  /** 手动批次中仍待判题的运行，按用例顺序。 */
  const manualOpen = computed(() => {
    const current = batch.value
    if (!current || current.mode !== 'D0') return []
    return current.items.filter(item => item.run?.status === 'PENDING')
  })

  /** 终端命令：包含全部待判题用例的请求。不含 Key，Key 只在本机配置文件中。 */
  const manualCommand = computed(() => {
    const open = manualOpen.value
    if (!open.length) return ''
    return runCommand(open.map(item => ({ caseId: item.caseId, runId: item.runId!, request: makeRequest(item.run!.messages) })))
  })

  function copyManualCommand() {
    const text = manualCommand.value
    if (!text) return
    try {
      model.guardKey(text)
    } catch (err) {
      feedback.errorText.value = () => errorMessage(err)
      return
    }
    navigator.clipboard.writeText(text).then(
      () => { feedback.noticeText.value = () => t('已复制。粘贴到终端运行即可。', 'Copied. Paste it into the terminal and run it.') },
      () => { feedback.errorText.value = () => t('无法写入剪贴板，请允许浏览器的剪贴板权限后重试。', 'Could not write to the clipboard. Allow clipboard access and try again.') },
    )
  }

  /** 手动批次：粘贴内容能解析且覆盖全部待判题用例时，才允许提交。 */
  /** 粘贴内容的解析错误（如缺少用例）；内容为空时不提示，避免初次打开就报错。 */
  const manualError = computed<string | null>(() => {
    const text = manual.pasted.value
    if (!text.trim()) return null
    try {
      parseOutputs(text, manualOpen.value.map(item => item.runId!))
      return null
    } catch (err) {
      return err instanceof Error ? err.message : String(err)
    }
  })
  const manualReady = computed(() =>
    manualOpen.value.length > 0 && manual.pasted.value.trim() !== '' && manualError.value === null)

  async function gradeManual() {
    const current = batch.value
    if (!current || !manualReady.value || feedback.busy.value) return
    const open = manualOpen.value
    const outputs = parseOutputs(manual.pasted.value, open.map(item => item.runId!))
    await feedback.action(async () => {
      await manual.gradeAll(open.map(item => item.run!), outputs, saved => {
        const target = current.items.find(item => item.runId === saved.runId)
        if (target) {
          target.run = saved
          target.state = 'done'
        }
        if (run.value?.runId === saved.runId) run.value = saved
        historyRevision.value++
      })
      const summary = summarize(current)
      feedback.noticeText.value = () => t(
        `判题完成：通过 ${summary.passed}，未通过 ${summary.failed}。`,
        `Graded: ${summary.passed} passed, ${summary.failed} failed.`,
      )
    })
  }

  /** 在批次结果中切换焦点用例，下方显示它的正文与判定细节。 */
  function focusCase(caseId: string) {
    const item = batch.value?.items.find(entry => entry.caseId === caseId)
    if (!item?.run) return
    run.value = item.run
    runGrading.value = problem.value?.cases.find(entry => entry.caseId === caseId)?.grading
    const url = new URL(location.href)
    url.searchParams.set('run', item.run.runId)
    history.replaceState(null, '', url)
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
      problem.value = { ...problem.value, title: data.title, description: data.description }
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
  function clearAccountState() {
    profile.value = undefined
    authRequired.value = true
    problem.value = undefined
    run.value = undefined
    prompt.value = ''
    conflict.value = undefined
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
    authRequired.value = true
    loading.value = false
  }

  onMounted(async () => {
    authListeners.add(onAuthRequired)
    accountMode.value = await detectAccountMode().catch(() => false)
    if (!accountMode.value) {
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

  onUnmounted(() => {
    authListeners.delete(onAuthRequired)
    if (saveTimer !== undefined) clearTimeout(saveTimer)
  })

  return {
    model, feedback, direct, manual,
    problems, view, problem, historical, publicCase, run, runGrading, slot, prompt, restoreTemplate, preview, requestJson, snapshotDraft, mode, loading, settingsOpen,
    accountMode, profile, authRequired, conflict, draftSaving, historyRevision,
    load, selectProblem, showList, selectCase, setMode, freeze, copyText, download,
    batch, manualReady, manualError, manualCommand, copyManualCommand, stopBatch, gradeManual, focusCase,
    openRun, signedIn, signOut, accountDeleted, useServerDraft, overwriteDraft, copyDraftToCurrent, changeLocale,
  }
}
