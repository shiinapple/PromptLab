<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { readProblem, readProblems, errorMessage, ApiError, type Problem, type ProblemSummary, type Run } from '../practice/api'
import { archiveRun, readDraft, readHistory, unarchive, writeDraft, readSettings, type HistoryItem } from '../practice/account'
import { editableSlot } from '../practice/slot'
import { categoryLabel, difficultyLabel } from '../practice/labels'
import { importResponse } from '../practice/d0'
import { DEFAULT_PREFS } from '../practice/settings'
import { profile, session } from '../lib/session'
import { runDirect, createManualRun, manualRequestJson, submitManual, archive } from '../lib/run'
import { validModel } from '../model/connection'
import ResultPanel from './ResultPanel.vue'

const props = defineProps<{ problemId: string }>()
const emit = defineEmits<{ openModel: [] }>()

const problem = ref<Problem>()
const summary = ref<ProblemSummary>()
const loadError = ref('')

const leftTab = ref<'desc' | 'history'>('desc')
const history = ref<HistoryItem[]>([])
const historyError = ref('')

const mode = ref<'direct' | 'manual'>('direct')
const caseId = ref('')
const text = ref('')
const notice = ref('')

const running = ref(false)
const streamText = ref('')
const run = ref<Run>()
const manualRun = ref<Run>()
const manualRaw = ref('')
const confirmed = ref(false)
const archived = ref(false)
let controller: AbortController | undefined

const prefs = reactive({ fontSize: DEFAULT_PREFS.fontSize as number, tabSize: DEFAULT_PREFS.tabSize as number, wordWrap: DEFAULT_PREFS.wordWrap as boolean })
const editorStyle = computed(() => ({
  fontSize: `${prefs.fontSize}px`,
  tabSize: prefs.tabSize,
  whiteSpace: prefs.wordWrap ? 'pre-wrap' : 'pre',
}))

const slot = computed(() => (problem.value ? editableSlot(problem.value) : undefined))
const variableNames = computed(() => Object.keys(problem.value?.cases.find(c => c.caseId === caseId.value)?.variables ?? {}))
const tag = (name: string) => '{{' + name + '}}'
const configured = computed(() => !!profile.value && validModel(profile.value.model))
const accountMode = computed(() => session.state === 'user')
const passedRun = computed(() => run.value?.verdict === 'PASSED' && run.value.problemId === props.problemId)

// 草稿：账号模式存服务端（带 revision 乐观锁），本地模式只存浏览器。
const localKey = () => `prompt-practice:draft:${props.problemId}`
let revision = 0
let savedText = ''
let savedCase = ''
const draftState = ref<'local' | 'saving' | 'saved' | 'conflict' | 'error'>('local')
const conflict = ref<{ serverRevision: number } | undefined>()
let timer: ReturnType<typeof setTimeout> | undefined

onMounted(async () => {
  try {
    problem.value = await readProblem(props.problemId, 'zh-CN')
    summary.value = (await readProblems('zh-CN')).items.find(i => i.problemId === props.problemId)
    const name = slot.value?.name ?? ''
    const fallback = problem.value.defaultSlots[name] ?? ''
    caseId.value = problem.value.cases[0]?.caseId ?? ''
    if (accountMode.value) {
      const s = await readSettings().catch(() => undefined)
      if (s) Object.assign(prefs, { fontSize: s.editorPrefs.fontSize ?? prefs.fontSize, tabSize: s.editorPrefs.tabSize ?? prefs.tabSize, wordWrap: s.editorPrefs.wordWrap ?? prefs.wordWrap })
      const { draft } = await readDraft(props.problemId, problem.value.version)
      revision = draft?.revision ?? 0
      if (draft && draft.caseId) caseId.value = draft.caseId
      text.value = draft?.slots[name] ?? fallback
      draftState.value = 'saved'
    } else {
      text.value = localStorage.getItem(localKey()) ?? fallback
    }
    savedText = text.value
    savedCase = caseId.value
  } catch (err) {
    loadError.value = errorMessage(err)
  }
  if (accountMode.value) await loadHistory()
})

onUnmounted(() => {
  controller?.abort()
  clearTimeout(timer)
})

watch([text, caseId], () => {
  try { localStorage.setItem(localKey(), text.value) } catch { /* 存储不可用时只保留本次内容 */ }
  if (!accountMode.value || !problem.value) return
  if (conflict.value) return
  clearTimeout(timer)
  timer = setTimeout(saveDraft, 800)
})

async function saveDraft() {
  if (!problem.value || !slot.value || conflict.value) return
  if (text.value === savedText && caseId.value === savedCase) return
  const snapshot = text.value
  const snapshotCase = caseId.value
  draftState.value = 'saving'
  try {
    const { draft } = await writeDraft(props.problemId, {
      version: problem.value.version, caseId: snapshotCase, slots: { [slot.value.name]: snapshot }, revision,
    })
    revision = draft.revision
    savedText = snapshot
    savedCase = snapshotCase
    draftState.value = 'saved'
  } catch (err) {
    if (err instanceof ApiError && err.code === 'DRAFT_REVISION_CONFLICT') {
      conflict.value = { serverRevision: Number(err.details.serverRevision ?? 0) }
      draftState.value = 'conflict'
    } else {
      draftState.value = 'error'
      notice.value = errorMessage(err)
    }
  }
}

/** 冲突时采用服务器版本，本地未保存的改动会被替换。 */
async function useServerDraft() {
  if (!problem.value || !slot.value) return
  const { draft } = await readDraft(props.problemId, problem.value.version)
  revision = draft?.revision ?? 0
  text.value = draft?.slots[slot.value.name] ?? problem.value.defaultSlots[slot.value.name] ?? ''
  if (draft?.caseId) caseId.value = draft.caseId
  savedText = text.value
  savedCase = caseId.value
  conflict.value = undefined
  draftState.value = 'saved'
}

/** 冲突时以本地内容覆盖服务器草稿。 */
function overwriteServerDraft() {
  if (!conflict.value) return
  revision = conflict.value.serverRevision
  savedText = ''
  savedCase = ''
  conflict.value = undefined
  saveDraft()
}

async function loadHistory() {
  if (!accountMode.value) return
  try {
    history.value = (await readHistory(props.problemId)).items
    historyError.value = ''
  } catch (err) {
    historyError.value = errorMessage(err)
  }
}

async function toggleArchive(h: HistoryItem) {
  try {
    if (h.submissionId) await unarchive(h.submissionId)
    else await archiveRun(h.runId)
    await loadHistory()
  } catch (err) {
    historyError.value = errorMessage(err)
  }
}

function resetPrompt() {
  if (!problem.value || !slot.value) return
  if (!confirm('把 Prompt 恢复为题目默认内容？')) return
  text.value = problem.value.defaultSlots[slot.value.name] ?? ''
}

async function runDirectNow() {
  if (!problem.value || running.value) return
  if (!configured.value || !profile.value) {
    emit('openModel')
    return
  }
  running.value = true
  notice.value = ''
  archived.value = false
  streamText.value = ''
  controller = new AbortController()
  try {
    run.value = await runDirect(problem.value, caseId.value, text.value, profile.value, {
      signal: controller.signal,
      onText: t => { streamText.value = t },
    })
  } catch (err) {
    notice.value = errorMessage(err)
  } finally {
    running.value = false
    controller = undefined
    await loadHistory()
  }
}

function stop() {
  controller?.abort()
}

async function startManual() {
  if (!problem.value) return
  notice.value = ''
  manualRaw.value = ''
  confirmed.value = false
  try {
    manualRun.value = await createManualRun(problem.value, caseId.value, text.value)
  } catch (err) {
    notice.value = errorMessage(err)
  }
}

async function onFile(e: Event) {
  const input = e.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  try {
    manualRaw.value = await importResponse(file)
    notice.value = '已提取完整正文，请确认它属于当前运行。'
  } catch (err) {
    notice.value = errorMessage(err)
  }
}

async function saveManual() {
  if (!manualRun.value) return
  if (!confirmed.value) {
    notice.value = '请先确认粘贴的是完整的 assistant 正文。'
    return
  }
  try {
    run.value = await submitManual(manualRun.value, manualRaw.value)
    manualRun.value = undefined
    notice.value = ''
  } catch (err) {
    notice.value = errorMessage(err)
  } finally {
    await loadHistory()
  }
}

async function submit() {
  if (!run.value || !passedRun.value) return
  try {
    await archive(run.value.runId)
    archived.value = true
    notice.value = ''
    await loadHistory()
  } catch (err) {
    notice.value = errorMessage(err)
  }
}

function copyRequest() {
  if (!manualRun.value) return
  navigator.clipboard?.writeText(manualRequestJson(manualRun.value))
}

function onKey(e: KeyboardEvent) {
  if ((e.metaKey || e.ctrlKey) && e.key === 'Enter') {
    e.preventDefault()
    if (mode.value === 'direct') runDirectNow()
  }
}
</script>

<template>
  <div v-if="loadError" class="not-found">
    <p class="error">题目加载失败：{{ loadError }}</p>
    <a href="#/">返回题库</a>
  </div>
  <div v-else-if="!problem" class="not-found muted">加载中…</div>

  <div v-else class="workspace">
    <section class="pane left">
      <div class="pane-head">
        <div class="seg" role="tablist">
          <button type="button" role="tab" :class="{ on: leftTab === 'desc' }" @click="leftTab = 'desc'">题目</button>
          <button v-if="accountMode" type="button" role="tab" :class="{ on: leftTab === 'history' }" @click="leftTab = 'history'; loadHistory()">
            提交记录<span v-if="history.length" class="count">{{ history.length }}</span>
          </button>
        </div>
        <div class="pager">
          <a href="#/" title="返回题库" aria-label="返回题库">≡</a>
        </div>
      </div>

      <div v-if="leftTab === 'desc'" class="pane-body">
        <h1 class="p-title">{{ problem.problemId }}. {{ problem.title }}</h1>
        <div class="meta">
          <span v-if="summary">{{ categoryLabel(summary.category) }}</span>
          <span v-if="summary">{{ difficultyLabel(summary.difficulty) }}</span>
          <span>v{{ problem.version }}</span>
        </div>
        <p v-for="(para, i) in problem.description.split('\n')" :key="i" class="desc">{{ para }}</p>

        <h3 class="section-label">样例输入</h3>
        <div v-for="c in problem.cases" :key="c.caseId" class="example">
          <div class="example-id">{{ c.caseId }}</div>
          <div v-for="(val, key) in c.variables" :key="key" class="example-row">
            <code>{{ key }}</code>
            <span>{{ val }}</span>
          </div>
        </div>
      </div>

      <div v-else class="pane-body">
        <p v-if="historyError" class="error">{{ historyError }}</p>
        <p v-else-if="!history.length" class="muted empty-note">还没有提交记录。运行后会出现在这里。</p>
        <table v-else class="history">
          <tbody>
            <tr v-for="h in history" :key="h.runId">
              <td class="h-verdict" :class="h.verdict === 'PASSED' ? 'ok' : (h.verdict ? 'bad' : 'muted')">
                {{ h.verdict === 'PASSED' ? '通过' : h.verdict === 'FORMAT_ERROR' ? '格式错误' : h.verdict === 'WRONG_ANSWER' ? '答案错误' : h.status }}
              </td>
              <td>{{ h.mode === 'DIRECT' ? '直连' : '手动' }} · {{ h.caseId }}</td>
              <td class="muted h-time">{{ new Date(h.createdAt).toLocaleString('zh-CN', { hour12: false }) }}</td>
              <td class="h-action">
                <button v-if="h.submissionId || h.status === 'COMPLETED'" class="text-btn" type="button" @click="toggleArchive(h)">
                  {{ h.submissionId ? '取消归档' : '归档' }}
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <section class="pane right" @keydown="onKey">
      <div class="pane-head">
        <div class="editor-actions">
          <span class="slot-label">{{ slot?.role === 'system' ? 'System Prompt' : 'User Prompt' }}</span>
          <label class="scenario">
            用例
            <select v-model="caseId">
              <option v-for="c in problem.cases" :key="c.caseId" :value="c.caseId">{{ c.caseId }}</option>
            </select>
          </label>
        </div>
        <div class="editor-actions">
          <div class="seg" role="tablist" aria-label="运行方式">
            <button type="button" role="tab" :class="{ on: mode === 'direct' }" @click="mode = 'direct'">直连模型</button>
            <button type="button" role="tab" :class="{ on: mode === 'manual' }" @click="mode = 'manual'">手动粘贴</button>
          </div>
          <button class="text-btn" type="button" @click="resetPrompt">重置</button>
        </div>
      </div>

      <div v-if="conflict" class="draft-conflict" role="alert">
        服务器上的草稿已被更新。
        <button class="text-btn" type="button" @click="useServerDraft">采用服务器版本</button>
        <button class="text-btn" type="button" @click="overwriteServerDraft">用当前内容覆盖</button>
      </div>

      <div class="editor">
        <textarea v-model="text" spellcheck="false" placeholder="在这里编写 Prompt" aria-label="Prompt 编辑区" :style="editorStyle" />
      </div>
      <div class="editor-foot">
        <span v-if="variableNames.length">
          用例变量 <code v-for="v in variableNames" :key="v">{{ tag(v) }}</code>
        </span>
        <span class="muted">
          <template v-if="accountMode">{{ { local: '', saving: '草稿保存中…', saved: '草稿已保存', conflict: '草稿冲突', error: '草稿保存失败' }[draftState] }} · </template>
          {{ mode === 'direct' ? 'Ctrl / ⌘ + Enter 运行' : '手动：生成请求 → 外部执行 → 粘贴正文' }}
        </span>
      </div>

      <div class="console">
        <div class="console-bar">
          <span class="console-title">测试结果</span>
          <div class="console-actions">
            <button v-if="mode === 'direct' && running" class="btn" type="button" @click="stop">停止</button>
            <button v-else-if="mode === 'direct'" class="btn" type="button" @click="runDirectNow">运行</button>
            <button v-else class="btn" type="button" @click="startManual">生成请求</button>
            <button v-if="accountMode" class="btn primary" type="button" :disabled="!passedRun || archived" @click="submit">
              {{ archived ? '已提交' : '提交' }}
            </button>
          </div>
        </div>

        <div v-if="mode === 'manual' && manualRun" class="manual">
          <div class="manual-head">
            <span>1. 把下面的请求发给你的模型工具，执行后粘贴 assistant 正文</span>
            <button class="text-btn" type="button" @click="copyRequest">复制请求</button>
          </div>
          <pre class="request">{{ manualRequestJson(manualRun) }}</pre>
          <div class="manual-head">
            <span>2. 粘贴正文，或导入模型工具保存的响应文件（JSON，≤ 1 MiB）</span>
            <label class="text-btn file-btn">导入文件<input type="file" accept=".json,application/json" @change="onFile" /></label>
          </div>
          <textarea v-model="manualRaw" class="raw" spellcheck="false" placeholder="粘贴模型输出的 assistant 正文" />
          <label class="confirm"><input v-model="confirmed" type="checkbox" /> 我确认粘贴的是完整正文，没有截断</label>
          <div class="manual-actions">
            <button class="btn primary" type="button" :disabled="!manualRaw.trim()" @click="saveManual">保存判题</button>
          </div>
        </div>

        <p v-if="notice" class="notice" role="alert">{{ notice }}</p>
        <ResultPanel :run="run" :running="running" :stream-text="streamText" />
      </div>
    </section>
  </div>
</template>
