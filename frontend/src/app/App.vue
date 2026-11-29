<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { usePractice } from '../practice/usePractice'
import { categoryLabel, runTitle, statusSymbol } from '../practice/labels'
import SettingsPanel from '../practice/SettingsPanel.vue'
import type { EditorPrefs, Settings } from '../practice/settings'
import { readSettings } from '../practice/settingsApi'
import ProblemPanel from '../practice/ProblemPanel.vue'
import ProblemList from '../practice/ProblemList.vue'
import PromptPanel from '../practice/PromptPanel.vue'
import DirectRunSection from '../practice/DirectRunSection.vue'
import ManualRunSection from '../practice/ManualRunSection.vue'
import BatchPanel from '../practice/BatchPanel.vue'
import CheckList from '../practice/CheckList.vue'
import HistoryPanel from '../practice/HistoryPanel.vue'
import LoginForm from '../account/LoginForm.vue'
import ModelSettings from '../model/ModelSettings.vue'
import OnboardingBanner from '../guide/OnboardingBanner.vue'
import CourseLesson from '../course/CourseLesson.vue'
import { lessons, type Lesson } from '../course/lessons'
import { dismissGuide, guideDismissed } from '../guide/guide'
import { getLocale, t, type Locale } from '../i18n/locale'

const {
  model: { store, transport, connection, syncConnection, ready },
  feedback: { busy, error, notice, action },
  direct: { text: directText, stage, seconds, pending, save, lastFailure },
  manual,
  problems, view, problem, historical, publicCase, run, runGrading, slot, prompt, restoreTemplate, preview, requestJson, snapshotDraft, mode, loading, settingsOpen,
  batch, manualReady, manualError, manualCommand, copyManualCommand, stopBatch, gradeManual, focusCase,
  load, selectProblem, showList, selectCase, setMode, freeze, copyText, download,
  accountMode, profile, authRequired, conflict, draftSaving, historyRevision, openRun, signedIn, signOut, accountDeleted, useServerDraft, overwriteDraft, copyDraftToCurrent, changeLocale,
} = usePractice()


const currentLocale = computed(() => getLocale())
const otherLocale = computed<Locale>(() => (currentLocale.value === 'en' ? 'zh-CN' : 'en'))

const title = computed(() => run.value ? runTitle(run.value, stage.value, !!pending.value, runGrading.value) : '')
const failed = computed(() => run.value?.status === 'FAILED'
  || run.value?.verdict === 'FORMAT_ERROR' || run.value?.verdict === 'WRONG_ANSWER')
const symbol = computed(() => (run.value ? statusSymbol(run.value.verdict, failed.value) : ''))

// ───── 导航：新手教程（课程）与题库（题目）两个区域 ─────
// 带题目或运行参数的链接直接进入题库，其余从新手教程开始。
const deepLink = new URLSearchParams(location.search)
const section = ref<'course' | 'bank'>(deepLink.has('problem') || deepLink.has('run') ? 'bank' : 'course')
const sideOpen = ref(true)
const lessonNo = ref(0)
const currentLesson = computed(() => lessons.find(item => item.n === lessonNo.value) ?? lessons[0])
/** 第 1 课连接真实题目 001；只有运行通过后才算完成。 */
const lessonDone = computed(() => run.value?.verdict === 'PASSED' && run.value.problemId === '001')
const doneCount = computed(() => (lessonDone.value ? 1 : 0))

const hasPractice = computed(() => section.value === 'course'
  ? currentLesson.value.problem === problem.value?.problemId && !!publicCase.value
  : !!problem.value && !!publicCase.value)

async function openLesson(item: Lesson) {
  section.value = 'course'
  lessonNo.value = item.n
  if (item.problem && problem.value?.problemId !== item.problem) await selectProblem(item.problem)
}
async function openProblem(id: string) {
  section.value = 'bank'
  await selectProblem(id)
}
function openBank() {
  section.value = 'bank'
  if (view.value !== 'list') showList()
}
function openCourse() {
  section.value = 'course'
  if (currentLesson.value.problem && problem.value?.problemId !== currentLesson.value.problem) {
    selectProblem(currentLesson.value.problem)
  }
}

const mainTitle = computed(() => {
  if (section.value === 'course') return currentLesson.value.guide ? t('怎么使用这个网站', 'How to use this site') : `第 ${currentLesson.value.n} 课 · ${currentLesson.value.title}`
  if (view.value === 'list' || !problem.value) return t('题库', 'Problems')
  return problem.value.title
})

// ───── 引导：未配置模型时自动显示，关闭后按账号记住 ─────
const guideOpen = ref<boolean>()
const guideUser = computed(() => (accountMode.value ? profile.value?.userId : undefined))
const showGuide = computed(() => guideOpen.value ?? (!ready() && !guideDismissed(guideUser.value)))
watch(guideUser, () => { guideOpen.value = undefined })
function closeGuide() {
  dismissGuide(guideUser.value)
  guideOpen.value = false
}

// 关闭弹窗后把焦点还给触发按钮，避免键盘用户丢失位置。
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
function onAccountDeleted() {
  prefsOpen.value = false
  accountDeleted()
}

function onPrefsSaved(saved: Settings) {
  editorPrefs.value = saved.editorPrefs
}

// ───── 分隔线拖动：左右宽度（%）与右下结果区高度（px） ─────
const lw = ref(46)
// 默认让下方“测试”栏占约一半的右侧高度（扣除顶栏与内边距），不低于原来的 300px。
const bh = ref(Math.max(300, Math.round((window.innerHeight - 110) * 0.5)))
const splitEl = ref<HTMLElement>()
function startVertical(event: PointerEvent) {
  const gutter = event.currentTarget as HTMLElement
  gutter.setPointerCapture(event.pointerId)
  gutter.classList.add('drag')
  const move = (ev: PointerEvent) => {
    const rect = splitEl.value!.getBoundingClientRect()
    lw.value = Math.min(75, Math.max(25, ((ev.clientX - rect.left - 8) / (rect.width - 16)) * 100))
  }
  const up = () => {
    gutter.classList.remove('drag')
    gutter.removeEventListener('pointermove', move)
    gutter.removeEventListener('pointerup', up)
  }
  gutter.addEventListener('pointermove', move)
  gutter.addEventListener('pointerup', up)
}
function startHorizontal(event: PointerEvent) {
  const gutter = event.currentTarget as HTMLElement
  const column = gutter.parentElement!
  gutter.setPointerCapture(event.pointerId)
  gutter.classList.add('drag')
  const move = (ev: PointerEvent) => {
    const rect = column.getBoundingClientRect()
    bh.value = Math.min(rect.height - 140, Math.max(120, rect.bottom - ev.clientY - 4))
  }
  const up = () => {
    gutter.classList.remove('drag')
    gutter.removeEventListener('pointermove', move)
    gutter.removeEventListener('pointerup', up)
  }
  gutter.addEventListener('pointermove', move)
  gutter.addEventListener('pointerup', up)
}
</script>

<template>
  <div v-if="accountMode && authRequired" class="auth-page">
    <header class="auth-top">
      <div class="brand">Prompt<span>Practice</span></div>
      <button type="button" class="text-btn" :disabled="busy || loading" :lang="otherLocale" @click="changeLocale(otherLocale)">
        {{ otherLocale === 'en' ? 'English' : '中文' }}
      </button>
    </header>
    <main class="auth-main">
      <LoginForm class="auth-card" @signed-in="signedIn" />
    </main>
  </div>
  <div v-else class="app">
    <header class="topbar">
      <div class="topbar-left">
        <div class="brand">Prompt<span>Practice</span></div>
        <nav class="nav" :aria-label="t('主导航', 'Main navigation')">
          <button type="button" :class="{ active: section === 'course' }" :aria-current="section === 'course' ? 'page' : undefined"
            :disabled="busy || loading" @click="openCourse">{{ t('新手教程', 'Course') }}</button>
          <button type="button" :class="{ active: section === 'bank' }" :aria-current="section === 'bank' ? 'page' : undefined"
            :disabled="busy || loading" @click="openBank">{{ t('题库', 'Problems') }}</button>
        </nav>
      </div>
      <div class="topbar-right">
        <button type="button" class="text-btn" :disabled="busy || loading" :lang="otherLocale" @click="changeLocale(otherLocale)">
          {{ otherLocale === 'en' ? 'English' : '中文' }}
        </button>
        <button type="button" class="text-btn" :disabled="busy" @click="guideOpen = true">{{ t('查看引导', 'Show guide') }}</button>
        <template v-if="accountMode && profile">
          <button type="button" class="text-btn" :disabled="busy" :aria-expanded="prefsOpen" aria-controls="settings-panel" @click="prefsOpen = !prefsOpen">
            {{ t('偏好设置', 'Preferences') }}
          </button>
          <span class="account-mail">{{ profile.email }}</span>
          <button type="button" class="text-btn" :disabled="busy" @click="signOut">{{ t('退出', 'Sign out') }}</button>
        </template>
        <button id="settings-toggle" type="button" class="model-btn" :class="{ on: ready() }" :disabled="busy"
          :aria-expanded="settingsOpen" aria-controls="model-settings" @click="settingsOpen = !settingsOpen">
          <span class="dot" aria-hidden="true" />{{ t('配置模型', 'Configure model') }}
        </button>
      </div>
    </header>

    <div class="frame">
      <aside class="side" :class="{ collapsed: !sideOpen }" :aria-label="section === 'course' ? t('课程目录', 'Course outline') : t('题目目录', 'Problem list')">
        <div class="side-head">
          <span class="side-name">{{ section === 'course' ? t('新手教程', 'Course') : t('题库', 'Problems') }}</span>
          <button type="button" class="collapse-btn" :aria-expanded="sideOpen" :aria-label="sideOpen ? t('收起目录', 'Collapse list') : t('展开目录', 'Expand list')"
            :title="sideOpen ? t('收起目录', 'Collapse list') : t('展开目录', 'Expand list')" @click="sideOpen = !sideOpen">
            <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="3" y="4" width="18" height="16" rx="2"/><path d="M9 4v16"/><path d="M15 10l-2 2 2 2"/></svg>
          </button>
        </div>
        <div class="side-body">
          <template v-if="section === 'course'">
            <template v-for="(item, index) in lessons" :key="item.n">
              <div v-if="index === 0 || lessons[index - 1].group !== item.group" class="side-group">{{ item.group }}</div>
              <button type="button" class="side-item" :class="{ on: item.n === lessonNo }" :disabled="busy || loading"
                @click="openLesson(item)">
                <span class="no">{{ item.graduation ? '毕' : String(item.n).padStart(2, '0') }}</span>
                <span class="nm">{{ item.title }}</span>
                <span v-if="item.n === 1 && lessonDone" class="st done">✓</span>
              </button>
            </template>
          </template>
          <template v-else>
            <button v-for="item in problems" :key="item.problemId" type="button" class="side-item"
              :class="{ on: problem?.problemId === item.problemId }" :disabled="busy || loading" @click="openProblem(item.problemId)">
              <span class="no">{{ item.problemId }}</span>
              <span class="nm">{{ item.title }}</span>
              <span class="st">{{ categoryLabel(item.category) }}</span>
            </button>
          </template>
        </div>
      </aside>

      <main class="main">
          <div class="main-head">
            <h1 class="main-title">{{ mainTitle }}</h1>
            <span class="main-sub">
              <template v-if="section === 'course'">{{ t('新手教程', 'Course') }} · {{ doneCount }} / 13 {{ t('已完成', 'completed') }}</template>
              <template v-else>{{ t('题库', 'Problems') }}<template v-if="problem && view !== 'list'"> · {{ problem.problemId }}</template></template>
            </span>
            <button v-if="section === 'bank' && view !== 'list'" type="button" class="text-btn" :disabled="busy || loading" @click="showList">
              {{ t('返回题库列表', 'Back to list') }}
            </button>
          </div>

          <p v-if="loading" role="status" class="empty">{{ t('正在加载题目…', 'Loading problem…') }}</p>
          <div v-if="conflict" class="feedback error" role="alert" aria-live="assertive">
            {{ t(`草稿在其他地方已更新（服务器 revision ${conflict.serverRevision}）。`,
              `The draft changed elsewhere (server revision ${conflict.serverRevision}).`) }}
            <button type="button" :disabled="busy" @click="useServerDraft">{{ t('使用服务器版本', 'Use server draft') }}</button>
            <button type="button" :disabled="busy" @click="overwriteDraft">{{ t('用本地编辑覆盖', 'Overwrite with my edits') }}</button>
          </div>
          <div v-if="error" class="feedback error" role="alert" aria-live="assertive">{{ error }}</div>
          <p v-if="notice" class="feedback" role="status">{{ notice }}</p>
          <button v-if="!problem && !problems.length && !loading && section === 'bank'" type="button" @click="load">{{ t('重新加载', 'Reload') }}</button>
          <OnboardingBanner v-if="showGuide" @configure="settingsOpen = true; guideOpen = false"
            @use-manual="setMode('D0'); closeGuide()" @close="closeGuide" />

          <div v-if="section === 'bank' && view === 'list'" class="bank-list">
            <ProblemList :problems="problems" :loading="loading" @open="openProblem" />
          </div>

          <div v-else ref="splitEl" class="split" :style="{ '--lw': lw + '%', '--bh': bh + 'px' }">
            <section class="pane left" :aria-label="section === 'course' ? t('题目', 'Problem') : t('题目描述', 'Problem')">
              <div class="pane-head"><span>{{ section === 'course' ? t('题目', 'Problem') : t('题目描述', 'Problem') }}</span></div>
              <div class="pane-body">
                <CourseLesson v-if="section === 'course'" :lesson="currentLesson" :done="lessonDone" />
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
                <p v-else class="empty">{{ t('这一课没有练习。想练习，请到第 1 课或题库。', 'This lesson has no exercise. Try lesson 1 or the problem list.') }}</p>
              </div>
            </section>

            <div class="gutter-v" role="separator" aria-orientation="vertical" :aria-label="t('拖动调整左右宽度', 'Drag to resize')"
              :title="t('拖动调整宽度', 'Drag to resize')" @pointerdown="startVertical" />

            <div class="rcol">
              <section class="pane prompt-pane" :aria-label="t('提示词', 'Prompt')">
                <PromptPanel v-model="prompt" :idle="!hasPractice" :editor-prefs="editorPrefs" :role="slot?.role" :preview="preview" :mode="mode" :connection="connection" :busy="busy || loading"
                  :settings-open="settingsOpen" :historical="historical" :has-run="!!run" @update:mode="setMode"
                  @restore="restoreTemplate" @configure="settingsOpen = true" @run="freeze" />
              </section>

              <div class="gutter-h" role="separator" aria-orientation="horizontal" :aria-label="t('拖动调整上下高度', 'Drag to resize height')"
                :title="t('拖动调整高度', 'Drag to resize height')" @pointerdown="startHorizontal" />

              <section class="pane result" :aria-label="t('测试', 'Test')">
                <div class="pane-head"><span>{{ t('测试', 'Test') }}</span></div>
                <div class="pane-body">
                  <template v-if="batch">
                    <div class="section-heading">
                      <h3 id="batch-heading">{{ t('测试全部用例', 'All cases') }} · {{ batch.mode === 'DIRECT' ? t('直连', 'Direct') : t('手动', 'Manual') }}</h3>
                    </div>
                    <BatchPanel :batch="batch" :focused-run-id="run?.runId" @focus="focusCase" />
                    <template v-if="batch.mode === 'D0' && manualCommand">
                      <ManualRunSection :command="manualCommand" :pasted="manual.pasted.value" :busy="busy" :ready="manualReady" :error="manualError"
                        @copy-command="copyManualCommand" @update:pasted="manual.pasted.value = $event" @grade="gradeManual" />
                    </template>
                  </template>

                  <template v-if="run">
                    <div class="section-heading" id="run-heading">
                      <h3>{{ t('本次运行', 'Current run') }} ·
                        {{ run.mode === 'DIRECT' ? t('直连', 'Direct') : t('手动', 'Manual') }} · {{ run.caseId }}</h3>
                      <span id="run-status" class="mode" role="status" aria-live="polite" :class="{ passed: run.verdict === 'PASSED', failed }" :data-symbol="symbol">
                        {{ title }}
                      </span>
                    </div>
                    <p class="meta" id="run-id">{{ run.problemId }} · v{{ run.version }} · {{ run.caseId }}</p>
                    <p v-if="run.mode === 'DIRECT' && run.reported" class="meta">
                      {{ run.reported.modelId }} · {{ run.reported.durationMs }} ms
                    </p>
                    <details>
                      <summary>{{ t('冻结请求', 'Frozen request') }}</summary>
                      <pre id="frozen-request">{{ requestJson }}</pre>
                    </details>
                    <div v-if="run.mode === 'D0' && run.status === 'PENDING'" class="actions export">
                      <button type="button" :disabled="busy" @click="copyText(requestJson, () => t('请求已复制。', 'Request copied.'))">{{ t('复制此用例请求', 'Copy this case request') }}</button>
                      <button type="button" :disabled="busy" @click="download">{{ t('下载此用例请求', 'Download this case request') }}</button>
                    </div>
                    <p v-if="snapshotDraft !== undefined && problem?.problemId === run.problemId && problem?.version === run.version && prompt !== snapshotDraft" class="help">
                      {{ t('当前草稿有改动，本次运行仍使用冻结的请求。', 'The draft has changed. This run uses the frozen request.') }}
                    </p>
                    <DirectRunSection v-if="run.mode === 'DIRECT'" :run="run" :selected-mode="mode" :busy="busy" :error="error"
                      :stage="stage" :seconds="seconds" :unsaved="!!pending" :text="directText" :failure="lastFailure"
                      @stop="stopBatch" @retry-save="action(save)" @use-manual="setMode('D0')" />
                    <template v-if="run.rawOutput !== null">
                      <div class="section-heading">
                        <h3>{{ t('模型原始正文', 'Original model output') }}</h3>
                        <button type="button" :disabled="busy" @click="copyText(run.rawOutput, () => t('正文已复制。', 'Output copied.'))">{{ t('复制正文', 'Copy output') }}</button>
                      </div>
                      <pre id="graded-raw">{{ run.rawOutput }}</pre>
                    </template>
                    <CheckList v-if="run.checks" :checks="run.checks" />
                  </template>

                  <p v-if="!batch && !run" class="empty">{{ t('请先在上方写 Prompt 并点击运行。', 'Write a prompt above and run it.') }}</p>
                </div>
              </section>
            </div>
          </div>
      </main>
    </div>

    <div v-if="settingsOpen" class="modal-backdrop" @click.self="closeSettings">
      <div id="model-settings" class="modal" role="dialog" aria-modal="true" aria-labelledby="connection-title">
        <ModelSettings :store="store" :transport="transport" @saved="syncConnection" @close="closeSettings" />
      </div>
    </div>
    <div v-if="accountMode && prefsOpen && profile" class="modal-backdrop" @click.self="prefsOpen = false">
      <div id="settings-panel" class="modal" role="dialog" aria-modal="true">
        <SettingsPanel @saved="onPrefsSaved" @close="prefsOpen = false" @deleted="onAccountDeleted" />
      </div>
    </div>
  </div>
</template>
