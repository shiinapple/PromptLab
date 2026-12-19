<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { usePractice } from '../practice/usePractice'
import { categoryLabel, runTitle, statusSymbol } from '../practice/labels'
import SettingsPanel from '../practice/SettingsPanel.vue'
import type { EditorPrefs, Settings } from '../practice/settings'
import { readSettings } from '../practice/settingsApi'
import PublicCases from '../practice/PublicCases.vue'
import ProblemPanel from '../practice/ProblemPanel.vue'
import PromptPanel from '../practice/PromptPanel.vue'
import DirectRunSection from '../practice/DirectRunSection.vue'
import ManualRunSection from '../practice/ManualRunSection.vue'
import ManualBatchSection from '../practice/ManualBatchSection.vue'
import Coach from '../practice/Coach.vue'
import CheckList from '../practice/CheckList.vue'
import ProblemList from '../practice/ProblemList.vue'
import BatchSummary from '../practice/BatchSummary.vue'
import CourseLesson from '../course/CourseLesson.vue'
import { lessons, type Lesson } from '../course/lessons'
import ReferencePanel from '../practice/ReferencePanel.vue'
import HistoryPanel from '../practice/HistoryPanel.vue'
import LoginForm from '../account/LoginForm.vue'
import EmailLinks from '../account/EmailLinks.vue'
import ModelSettings from '../model/ModelSettings.vue'
import GuideDialog from '../guide/GuideDialog.vue'
import AdminPanel from '../admin/AdminPanel.vue'
import { isAdmin } from '../admin/adminApi'
import { dismissGuide, guideDismissed } from '../guide/guide'
import { getLocale, t, type Locale } from '../i18n/locale'
import Dialog from '../ui/Dialog.vue'
import LegalPage from '../legal/LegalPage.vue'
import { legalKindFromHash } from '../legal/legal'

const {
  model: { store, transport, connection, syncConnection, ready },
  feedback: { busy, error, notice, action },
  direct: { text: directText, stage, seconds, pending, save, stop, lastFailure },
  manual: { raw, confirmed, edit, importFile, grade },
  problems, view, problem, historical, publicCase, run, runGrading, runCheckNames, runReferenceNames, slot, prompt, restoreTemplate, preview, requestJson, snapshotDraft, mode, loading, settingsOpen,
  manualBatch, manualPasted, manualError, manualCommand, gradeManualBatch,
  discardDraft, load, selectProblem, showList, selectCase, setMode, freeze, runAllCases, retryBatch, canRetryBatch, stopBatch, copyText, download, progress, batch,
  accountMode, profile, authRequired, conflict, draftSaving, historyRevision, openRun, signedIn, signOut, accountDeleted, useServerDraft, overwriteDraft, copyDraftToCurrent, changeLocale,
} = usePractice()

// 隐私政策/服务条款通过 #privacy、#terms 打开，替换主区域内容；练习状态保留在内存里。
const legal = ref(legalKindFromHash(location.hash))
const onHashChange = () => { legal.value = legalKindFromHash(location.hash); window.scrollTo(0, 0) }
window.addEventListener('hashchange', onHashChange)
onBeforeUnmount(() => window.removeEventListener('hashchange', onHashChange))

const currentLocale = computed(() => getLocale())
const otherLocale = computed<Locale>(() => (currentLocale.value === 'en' ? 'zh-CN' : 'en'))

const title = computed(() => run.value ? runTitle(run.value, stage.value, !!pending.value, runGrading.value) : '')
const failed = computed(() => run.value?.status === 'FAILED'
  || run.value?.verdict === 'FORMAT_ERROR' || run.value?.verdict === 'WRONG_ANSWER')
const symbol = computed(() => (run.value ? statusSymbol(run.value.verdict, failed.value) : ''))

// 引导：未配置模型时自动显示，关闭后按账号记住；undefined 表示按默认规则决定。
const guideOpen = ref<boolean>()
const guideUser = computed(() => (accountMode.value ? profile.value?.userId : undefined))
const showGuide = computed(() => guideOpen.value ?? (!ready() && !guideDismissed(guideUser.value)))
watch(guideUser, () => { guideOpen.value = undefined })
/** 登录后进入；刚注册的新用户先看引导，再进新手教程（第 0 课）。 */
async function onSignedIn(registered: boolean) {
  await signedIn()
  if (!registered) return
  section.value = 'course'
  lessonNo.value = 0
  guideOpen.value = true
}
function closeGuide() {
  dismissGuide(guideUser.value)
  guideOpen.value = false
}

// 关闭设置后把焦点还给触发按钮，避免键盘用户丢失位置。
async function closeSettings() {
  settingsOpen.value = false
  await nextTick()
  document.getElementById('settings-toggle')?.focus()
}

const prefsOpen = ref(false)
const editorPrefs = ref<EditorPrefs>({})
// 账号登录后读取一次编辑器偏好；失败时保持默认值，不影响练习。
watch(profile, async current => {
  if (!current) return
  try {
    editorPrefs.value = (await readSettings()).editorPrefs
  } catch {
    editorPrefs.value = {}
  }
}, { immediate: true })
// 题库管理入口只对名单内账号显示；名单由服务端配置，前端只探测一次。
const admin = ref(false)
const adminOpen = ref(false)
watch(profile, async current => {
  admin.value = !!current && accountMode.value && await isAdmin()
  if (!admin.value) adminOpen.value = false
}, { immediate: true })

function onAccountDeleted() {
  prefsOpen.value = false
  accountDeleted()
}

function onEmailVerified() {
  if (profile.value) profile.value = { ...profile.value, emailVerified: true }
}

function onPrefsSaved(saved: Settings) {
  editorPrefs.value = saved.editorPrefs
}

// ───── 导航：新手教程（课程）与题库（题目）两个区域 ─────
// 带题目或运行参数的链接直接进入题库，其余从新手教程开始；首页（第 0 课与题库列表）不能做题。
const deepLink = new URLSearchParams(location.search)
const section = ref<'course' | 'bank'>(deepLink.has('problem') || deepLink.has('run') ? 'bank' : 'course')
const lessonNo = ref(0)
const currentLesson = computed(() => lessons.find(item => item.n === lessonNo.value) ?? lessons[0])

/** 某题的所有用例都已通过。 */
function passed(problemId: string | null): boolean {
  const entry = progress.value.find(item => item.problemId === problemId)
  return !!entry && entry.casesPassed === entry.casesTotal
}
const lessonDone = computed(() => passed(currentLesson.value.problem))
const doneCount = computed(() => lessons.filter(item => item.problem && passed(item.problem)).length)
const lessonCount = lessons.filter(item => item.problem).length

// 当前页面是否有可练习的题目：课程里只有连接了题目的课才有。
const hasPractice = computed(() => section.value === 'course'
  ? currentLesson.value.problem === problem.value?.problemId && !!publicCase.value
  : !!problem.value && !!publicCase.value)

/** 在隐私政策/服务条款页点导航时回到练习界面。 */
function leaveLegal() {
  if (legal.value) location.hash = ''
}
async function openLesson(item: Lesson) {
  leaveLegal()
  section.value = 'course'
  lessonNo.value = item.n
  if (item.problem && problem.value?.problemId !== item.problem) await selectProblem(item.problem)
}
async function openProblem(id: string) {
  leaveLegal()
  section.value = 'bank'
  adminOpen.value = false
  await selectProblem(id)
}
function openBank() {
  leaveLegal()
  section.value = 'bank'
  adminOpen.value = false
  if (view.value !== 'list') showList()
}
function openCourse() {
  leaveLegal()
  section.value = 'course'
  adminOpen.value = false
  if (currentLesson.value.problem && problem.value?.problemId !== currentLesson.value.problem) {
    selectProblem(currentLesson.value.problem)
  }
}

const mainTitle = computed(() => {
  if (section.value === 'course') return currentLesson.value.guide ? t('怎么使用这个网站', 'How to use this site') : `第 ${currentLesson.value.n} 课 · ${currentLesson.value.title}`
  if (view.value === 'list' || !problem.value) return t('题库', 'Problems')
  return problem.value.title
})

// ───── 分隔线拖动：左右宽度（%）与右下结果区高度（px） ─────
const lw = ref(46)
const bh = ref(Math.max(300, Math.round((window.innerHeight - 110) * 0.5)))
const splitEl = ref<HTMLElement>()
/** 通用的分隔线拖动：按下后在分隔线上跟踪指针，松开时清理监听。 */
function drag(event: PointerEvent, onMove: (ev: PointerEvent) => void) {
  const gutter = event.currentTarget as HTMLElement
  gutter.setPointerCapture(event.pointerId)
  gutter.classList.add('drag')
  const up = () => {
    gutter.classList.remove('drag')
    gutter.removeEventListener('pointermove', onMove)
    gutter.removeEventListener('pointerup', up)
  }
  gutter.addEventListener('pointermove', onMove)
  gutter.addEventListener('pointerup', up)
}
function startVertical(event: PointerEvent) {
  drag(event, ev => {
    const rect = splitEl.value!.getBoundingClientRect()
    lw.value = Math.min(75, Math.max(25, ((ev.clientX - rect.left - 8) / (rect.width - 16)) * 100))
  })
}
function startHorizontal(event: PointerEvent) {
  const column = (event.currentTarget as HTMLElement).parentElement!
  drag(event, ev => {
    const rect = column.getBoundingClientRect()
    bh.value = Math.min(rect.height - 140, Math.max(120, rect.bottom - ev.clientY - 4))
  })
}
</script>

<template>
  <div v-if="accountMode && authRequired" class="auth-page">
    <header class="auth-top">
      <div class="brand">Prompt<span>Practice</span></div>
      <button type="button" class="top-btn" :disabled="busy || loading" :lang="otherLocale" @click="changeLocale(otherLocale)">
        {{ otherLocale === 'en' ? 'English' : '中文' }}
      </button>
    </header>
    <main class="auth-main">
      <!-- 未登录也要能看到隐私政策和服务条款（注册前必读），并处理邮件里的验证/重置链接。 -->
      <EmailLinks class="auth-card" @verified="onEmailVerified" @password-reset="accountDeleted" />
      <LoginForm class="auth-card" @signed-in="onSignedIn" />
    </main>
    <footer class="auth-legal legal-links">
      <a href="#privacy">{{ t('隐私政策', 'Privacy') }}</a>
      <a href="#terms">{{ t('服务条款', 'Terms') }}</a>
    </footer>
    <Dialog v-if="legal" @close="leaveLegal">
      <LegalPage :kind="legal" />
    </Dialog>
  </div>
  <div v-else class="app">
    <header class="topbar">
      <div class="topbar-left">
        <div class="brand">Prompt<span>Practice</span></div>
        <nav class="nav" :aria-label="t('主导航', 'Main navigation')">
          <button type="button" :class="{ active: section === 'course' && !adminOpen }" :aria-current="section === 'course' && !adminOpen ? 'page' : undefined"
            :disabled="busy || loading" @click="openCourse">{{ t('新手教程', 'Course') }}</button>
          <button type="button" :class="{ active: section === 'bank' && !adminOpen }" :aria-current="section === 'bank' && !adminOpen ? 'page' : undefined"
            :disabled="busy || loading" @click="openBank">{{ t('题库', 'Problems') }}</button>
        </nav>
      </div>
      <div class="topbar-right">
        <button type="button" class="top-btn" :disabled="busy || loading" :lang="otherLocale" @click="changeLocale(otherLocale)">
          {{ otherLocale === 'en' ? 'English' : '中文' }}
        </button>
        <button type="button" class="top-btn" :disabled="busy" @click="guideOpen = true">{{ t('查看引导', 'Show guide') }}</button>
        <span class="legal-links">
          <a href="#privacy">{{ t('隐私政策', 'Privacy') }}</a>
          <a href="#terms">{{ t('服务条款', 'Terms') }}</a>
        </span>
        <template v-if="accountMode && profile">
          <button type="button" class="top-btn" :disabled="busy" :aria-expanded="prefsOpen" aria-controls="settings-panel" @click="prefsOpen = !prefsOpen">
            {{ t('偏好设置', 'Preferences') }}
          </button>
          <button v-if="admin" id="admin-toggle" type="button" class="top-btn" :disabled="busy" :aria-expanded="adminOpen" aria-controls="admin-panel"
            @click="adminOpen = !adminOpen">{{ t('题库管理', 'Problem admin') }}</button>
          <span class="account-mail">{{ profile.displayName || profile.email }}</span>
          <button type="button" class="top-btn" :disabled="busy" @click="signOut">{{ t('退出', 'Sign out') }}</button>
        </template>
        <button id="settings-toggle" type="button" class="top-btn model-btn" :class="{ on: ready(), accent: !ready() }" :disabled="busy"
          :aria-expanded="settingsOpen" aria-controls="model-settings" @click="settingsOpen = !settingsOpen">
          <span class="dot" aria-hidden="true" />{{ t('配置模型', 'Configure model') }}
        </button>
      </div>
    </header>

    <div class="frame">
      <aside class="side" :aria-label="section === 'course' ? t('课程目录', 'Course outline') : t('题目目录', 'Problem list')">
        <div class="side-head">
          <span class="side-name">{{ section === 'course' ? t('新手教程', 'Course') : t('题库', 'Problems') }}</span>
        </div>
        <div class="side-body">
          <template v-if="section === 'course'">
            <template v-for="(item, index) in lessons" :key="item.n">
              <div v-if="index === 0 || lessons[index - 1].group !== item.group" class="side-group">{{ item.group }}</div>
              <button type="button" class="side-item" :class="{ on: item.n === lessonNo }" :disabled="busy || loading"
                @click="openLesson(item)">
                <span class="no">{{ item.graduation ? '毕' : String(item.n).padStart(2, '0') }}</span>
                <span class="nm">{{ item.title }}</span>
                <span v-if="passed(item.problem)" class="st done">✓</span>
              </button>
            </template>
          </template>
          <template v-else>
            <button v-for="item in problems" :key="item.problemId" type="button" class="side-item"
              :class="{ on: problem?.problemId === item.problemId && view !== 'list' }" :disabled="busy || loading" @click="openProblem(item.problemId)">
              <span class="no">{{ item.problemId }}</span>
              <span class="nm">{{ item.title }}</span>
              <span v-if="passed(item.problemId)" class="st done">✓</span>
              <span v-else class="st">{{ categoryLabel(item.category) }}</span>
            </button>
          </template>
        </div>
      </aside>

      <main class="main">
        <template v-if="true">
          <div class="main-head">
            <h1 class="main-title">{{ adminOpen ? t('题库管理', 'Problem admin') : mainTitle }}</h1>
            <span v-if="!adminOpen" class="main-sub">
              <template v-if="section === 'course'">{{ t('新手教程', 'Course') }} · {{ doneCount }} / {{ lessonCount }} {{ t('已完成', 'completed') }}</template>
              <template v-else>{{ t('题库', 'Problems') }}<template v-if="problem && view !== 'list'"> · {{ problem.problemId }}</template></template>
            </span>
            <button v-if="!adminOpen && section === 'bank' && view !== 'list'" type="button" class="text-btn" :disabled="busy || loading" @click="showList">
              {{ t('返回题库列表', 'Back to list') }}
            </button>
          </div>

          <p v-if="loading" role="status" class="empty">{{ t('正在加载题目…', 'Loading problem…') }}</p>
          <!-- 会话确认前不读取邮件链接，避免切换到登录页时丢失已从地址栏移除的令牌。 -->
          <EmailLinks v-if="accountMode && profile" :profile="profile" @verified="onEmailVerified" @password-reset="accountDeleted" />
          <div v-if="conflict" class="feedback error" role="alert" aria-live="assertive">
            {{ t(`草稿在其他地方已更新（服务器 revision ${conflict.serverRevision}）。`,
              `The draft changed elsewhere (server revision ${conflict.serverRevision}).`) }}
            <button type="button" :disabled="busy" @click="useServerDraft">{{ t('使用服务器版本', 'Use server draft') }}</button>
            <button type="button" :disabled="busy" @click="overwriteDraft">{{ t('用本地编辑覆盖', 'Overwrite with my edits') }}</button>
          </div>
          <div v-if="error" class="feedback error" role="alert" aria-live="assertive">{{ error }}</div>
          <p v-if="notice" class="feedback" role="status">{{ notice }}</p>
          <button v-if="!problems.length && !loading" type="button" @click="load">{{ t('重新加载', 'Reload') }}</button>

          <div v-if="adminOpen" class="bank-list">
            <AdminPanel @close="adminOpen = false" @published="load" />
          </div>

          <div v-else-if="section === 'bank' && view === 'list'" class="bank-list">
            <ProblemList :problems="problems" :progress="progress" :loading="loading" @open="openProblem" />
          </div>

          <div v-else ref="splitEl" class="split" :style="{ '--lw': lw + '%', '--bh': bh + 'px' }">
            <section class="pane left" :aria-label="t('题目描述', 'Problem')">
              <div class="pane-head"><span>{{ t('题目描述', 'Problem') }}</span></div>
              <div class="pane-body">
                <template v-if="section === 'course'">
                  <CourseLesson :lesson="currentLesson" :done="lessonDone" />
                  <PublicCases v-if="problem && publicCase && currentLesson.problem === problem.problemId"
                    :problem="problem" :public-case="publicCase" :loading="loading || busy" @select-case="selectCase" />
                </template>
                <ProblemPanel v-else-if="problem && publicCase" :problem="problem" :public-case="publicCase" :historical="historical" :loading="loading"
                  :show-history="accountMode" @current="selectProblem(problem.problemId)" @select-case="selectCase">
                  <template #history>
                    <p v-if="accountMode && historical" class="help">
                      <button type="button" :disabled="busy || loading" @click="copyDraftToCurrent">{{ t('复制到当前版本', 'Copy to current version') }}</button>
                    </p>
                    <HistoryPanel v-if="accountMode" :problem-id="problem.problemId" :revision="historyRevision" :busy="busy || loading"
                      @open="openRun" />
                  </template>
                </ProblemPanel>
              </div>
            </section>

            <div class="gutter-v" role="separator" aria-orientation="vertical" :aria-label="t('拖动调整左右宽度', 'Drag to resize')"
              :title="t('拖动调整宽度', 'Drag to resize')" @pointerdown="startVertical" />

            <div class="rcol">
              <section class="pane prompt-pane" :aria-label="t('提示词', 'Prompt')">
                <PromptPanel v-model="prompt" :idle="!hasPractice" :editor-prefs="editorPrefs" :role="slot?.role" :preview="preview" :mode="mode" :connection="connection" :busy="busy || loading"
                  :settings-open="settingsOpen" :historical="historical" :has-run="!!run" @update:mode="setMode"
                  :case-count="problem?.cases.length"
                  @restore="restoreTemplate" @configure="settingsOpen = true" @run="freeze" @run-all="runAllCases" />
              </section>

              <div class="gutter-h" role="separator" aria-orientation="horizontal" :aria-label="t('拖动调整上下高度', 'Drag to resize height')"
                :title="t('拖动调整高度', 'Drag to resize height')" @pointerdown="startHorizontal" />

              <section class="pane result" :aria-label="t('测试', 'Test')">
                <div class="pane-head"><span>{{ t('测试', 'Test') }}</span>
                  <button v-if="accountMode && problem && hasPractice" type="button" :disabled="busy || draftSaving || loading || !!conflict" @click="discardDraft">{{ t('清空草稿','Clear draft') }}</button>
                </div>
                <div class="pane-body">
                  <BatchSummary v-if="batch" :items="batch" :running="busy && batch.some(item => item.state === 'running' || item.state === 'waiting')"
                    @open="openRun" @stop="stopBatch" :retryable="canRetryBatch" @retry="retryBatch" />
                  <ManualBatchSection v-if="manualBatch" v-model:pasted="manualPasted" :command="manualCommand" :busy="busy" :error="manualError"
                    @copy-command="copyText(manualCommand, () => t('命令已复制，粘贴到终端运行。', 'Command copied. Paste it into your terminal.'))" @grade="gradeManualBatch" />

                  <template v-if="run && hasPractice">
                    <div class="section-heading">
                      <h3 id="run-heading">{{ t('本次运行', 'Current run') }} ·
                        {{ run.mode === 'DIRECT' ? t('直连', 'Direct') : t('手动', 'Manual') }} · {{ run.caseId }}</h3>
                      <span id="run-status" class="mode" role="status" aria-live="polite" :class="{ passed: run.verdict === 'PASSED', failed }" :data-symbol="symbol">
                        {{ title }}
                      </span>
                    </div>
                    <p class="meta" id="run-id">{{ run.problemId }} · v{{ run.version }} · {{ run.caseId }} · {{ run.runId }}</p>
                    <p v-if="run.mode === 'DIRECT' && run.reported" class="meta">
                      {{ run.reported.modelId }} · {{ run.reported.durationMs }} ms
                    </p>
                    <details>
                      <summary>{{ t('冻结请求', 'Frozen request') }}</summary>
                      <pre id="frozen-request">{{ requestJson }}</pre>
                    </details>
                    <p v-if="snapshotDraft !== undefined && problem?.problemId === run.problemId && problem?.version === run.version && prompt !== snapshotDraft" class="help">
                      {{ t('当前草稿有改动，本次运行仍使用冻结的请求。', 'The draft has changed. This run uses the frozen request.') }}
                    </p>
                    <DirectRunSection v-if="run.mode === 'DIRECT'" :run="run" :selected-mode="mode" :busy="busy" :error="error"
                      :stage="stage" :seconds="seconds" :unsaved="!!pending" :text="directText" :failure="lastFailure"
                      @stop="stop" @retry-save="action(save)" @use-manual="setMode('D0')" />
                    <ManualRunSection v-if="run.mode === 'D0' && run.status === 'PENDING' && !manualBatch" v-model:confirmed="confirmed"
                      :raw="raw" :busy="busy" @copy-request="copyText(requestJson, () => t('请求已复制。', 'Request copied.'))"
                      @download="download" @import-file="importFile" @edit="edit" @grade="grade" />
                    <template v-if="run.rawOutput !== null">
                      <div class="section-heading">
                        <h3>{{ t('模型原始正文', 'Original model output') }}</h3>
                        <button type="button" :disabled="busy" @click="copyText(run.rawOutput, () => t('正文已复制。', 'Output copied.'))">{{ t('复制正文', 'Copy output') }}</button>
                      </div>
                      <pre id="graded-raw">{{ run.rawOutput }}</pre>
                    </template>
                    <p v-if="typeof run.score === 'number'" id="run-score" class="score">
                      {{ t(`本用例得分 ${run.score} / 100`, `Case score ${run.score} / 100`) }}
                    </p>
                    <CheckList v-if="run.checks" :checks="run.checks" :names="runCheckNames" />
                    <Coach v-if="run.status === 'COMPLETED'" :key="run.runId" :run="run" :store="store" :profile="connection" :transport="transport" />
                    <ReferencePanel v-if="run.references?.length" :matches="run.references" :names="runReferenceNames" />
                  </template>

                  <p v-if="!batch && !(run && hasPractice)" class="empty">{{ t('请先在上方写 Prompt 并点击运行。', 'Write a prompt above and run it.') }}</p>
                </div>
              </section>
            </div>
          </div>
        </template>
      </main>
    </div>

    <Dialog v-if="legal" @close="leaveLegal">
      <LegalPage :kind="legal" />
    </Dialog>
    <GuideDialog v-if="showGuide" :store="store" :transport="transport" :model-ready="ready()"
      @saved="syncConnection" @use-manual="setMode('D0')" @close="closeGuide" />
    <Dialog v-if="settingsOpen" :closable="false" @close="closeSettings">
      <div id="model-settings" aria-labelledby="connection-title">
        <ModelSettings :store="store" :transport="transport" @saved="syncConnection" @close="closeSettings" />
      </div>
    </Dialog>
    <Dialog v-if="accountMode && prefsOpen && profile" :closable="false" @close="prefsOpen = false">
      <div id="settings-panel">
        <SettingsPanel :profile="profile" @profile="profile = $event" @saved="onPrefsSaved" @close="prefsOpen = false" @deleted="onAccountDeleted" />
      </div>
    </Dialog>
  </div>
</template>
