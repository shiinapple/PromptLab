<script setup lang="ts">
/**
 * 题库管理：选择题目 → 编辑下一版本的文件 → 校验（lint + 夹具判题）→ 保存草稿 → 发布。
 * 发布后的版本不可修改；导出按钮下载某版本的原始文件和内容哈希，便于写回 Git 的 content/problems。
 */
import { computed, onMounted, ref } from 'vue'
import { errorMessage } from '../practice/api'
import { getLocale, t } from '../i18n/locale'
import {
  checkDraft, discardDraft, exportVersion, listProblems, publishDraft, readDraft, saveDraft,
  type AdminDraft, type AdminProblem, type CheckReport, type Files,
} from './adminApi'

const emit = defineEmits<{ close: []; published: [] }>()

const problems = ref<AdminProblem[]>([])
const draft = ref<AdminDraft>()
const files = ref<Files>({})
const path = ref('')
const newId = ref('')
const newPath = ref('')
const report = ref<CheckReport>()
const busy = ref(false)
const error = ref('')
const notice = ref('')

const paths = computed(() => Object.keys(files.value).sort())
const dirty = computed(() => !!draft.value && JSON.stringify(files.value) !== JSON.stringify(draft.value.files))
const current = computed(() => problems.value.find(item => item.problemId === draft.value?.problemId))

// 预览当前语言的标题和说明；JSON 写到一半时不报错，只是不显示。
const preview = computed(() => {
  try {
    const text = JSON.parse(files.value[`i18n/${getLocale()}.json`] ?? '')
    return { title: String(text.title ?? ''), description: String(text.description ?? '') }
  } catch {
    return undefined
  }
})

/** 所有按钮共用：串行执行、统一显示错误。 */
async function act(work: () => Promise<void>) {
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    await work()
  } catch (err) {
    error.value = errorMessage(err)
  } finally {
    busy.value = false
  }
}

const refresh = async () => { problems.value = (await listProblems()).items }

function open(id: string) {
  return act(async () => {
    const loaded = await readDraft(id)
    draft.value = loaded
    files.value = { ...loaded.files }
    path.value = files.value['problem.json'] !== undefined ? 'problem.json' : paths.value[0] ?? ''
    report.value = undefined
  })
}

function openNew() {
  if (/^[0-9]{3}$/.test(newId.value)) return open(newId.value)
  error.value = t('题号是三位数字，例如 009。', 'Problem IDs are three digits, for example 009.')
}

function addFile() {
  const name = newPath.value.trim()
  if (!/^[a-z0-9_-]+(\/[a-zA-Z0-9_-]+)*\.json$/.test(name) || files.value[name] !== undefined) {
    error.value = t('文件名需形如 cases/case-2.json，且不能重复。', 'Use a new name such as cases/case-2.json.')
    return
  }
  files.value = { ...files.value, [name]: '{\n}\n' }
  path.value = name
  newPath.value = ''
  error.value = ''
}

function removeFile() {
  const { [path.value]: _removed, ...rest } = files.value
  files.value = rest
  path.value = paths.value[0] ?? ''
}

const check = () => act(async () => { report.value = await checkDraft(draft.value!.problemId, files.value) })

const save = () => act(async () => {
  const saved = await saveDraft(draft.value!.problemId, files.value, draft.value!.revision)
  draft.value = saved
  files.value = { ...saved.files }
  await refresh()
  notice.value = t('草稿已保存。', 'Draft saved.')
})

const publish = () => act(async () => {
  const { problemId, version } = await publishDraft(draft.value!.problemId, draft.value!.revision)
  draft.value = undefined
  report.value = undefined
  await refresh()
  emit('published')
  notice.value = t(`已发布 ${problemId} v${version}。`, `Published ${problemId} v${version}.`)
})

const discard = () => act(async () => {
  const id = draft.value!.problemId
  await discardDraft(id)
  await refresh()
  draft.value = undefined
  await open(id)
})

// 下载已发布版本的文件和哈希，按路径写入 content/problems/<id>/v<version>/ 即可入库。
const exportPublished = () => act(async () => {
  const { problemId, publishedVersion } = current.value!
  const exported = await exportVersion(problemId, publishedVersion!)
  const blob = new Blob([JSON.stringify({ problemId, version: publishedVersion, ...exported }, null, 2)], { type: 'application/json' })
  const link = document.createElement('a')
  link.href = URL.createObjectURL(blob)
  link.download = `${problemId}-v${publishedVersion}.json`
  link.click()
  URL.revokeObjectURL(link.href)
})

onMounted(() => act(refresh))
</script>

<template>
  <section id="admin-panel" class="panel admin" aria-labelledby="admin-heading">
    <div class="section-heading">
      <h2 id="admin-heading">{{ t('题库管理', 'Problem admin') }}</h2>
      <button type="button" @click="emit('close')">{{ t('返回练习', 'Back to practice') }}</button>
    </div>
    <div v-if="error" class="feedback error" role="alert">{{ error }}</div>
    <p v-if="notice" class="feedback" role="status">{{ notice }}</p>

    <div class="admin-layout">
      <nav :aria-label="t('题目', 'Problems')">
        <ul class="admin-list">
          <li v-for="item in problems" :key="item.problemId">
            <button type="button" :disabled="busy" :aria-current="draft?.problemId === item.problemId ? 'true' : undefined"
              @click="open(item.problemId)">{{ item.problemId }} · {{ item.title || t('未发布', 'Unpublished') }}</button>
            <span class="meta">
              {{ item.publishedVersion ? `v${item.publishedVersion}` : '' }}{{ item.draftRevision ? t(' · 有草稿', ' · draft') : '' }}
            </span>
          </li>
        </ul>
        <label class="meta" for="admin-new-id">{{ t('新题号', 'New problem ID') }}</label>
        <div class="inline">
          <input id="admin-new-id" v-model="newId" inputmode="numeric" maxlength="3" placeholder="009" />
          <button type="button" :disabled="busy" @click="openNew">{{ t('新建', 'Create') }}</button>
        </div>
      </nav>

      <div v-if="draft" class="admin-editor">
        <h3>{{ draft.problemId }} · v{{ draft.version }}
          <span class="meta">{{ draft.revision ? `rev ${draft.revision}` : t('未保存', 'not saved') }}{{ dirty ? t(' · 有改动', ' · edited') : '' }}</span>
        </h3>
        <div class="inline">
          <select id="admin-file" v-model="path" :aria-label="t('文件', 'File')">
            <option v-for="name in paths" :key="name" :value="name">{{ name }}</option>
          </select>
          <button type="button" :disabled="busy || !path" @click="removeFile">{{ t('删除文件', 'Remove file') }}</button>
          <input v-model="newPath" :aria-label="t('新文件路径', 'New file path')" placeholder="cases/case-2.json" />
          <button type="button" :disabled="busy" @click="addFile">{{ t('添加文件', 'Add file') }}</button>
        </div>
        <textarea v-if="path" id="admin-content" v-model="files[path]" rows="22" spellcheck="false" :aria-label="path" />

        <div class="actions">
          <button v-if="draft.revision" type="button" :disabled="busy" @click="discard">{{ t('放弃草稿', 'Discard draft') }}</button>
          <button v-if="current?.publishedVersion" type="button" :disabled="busy" @click="exportPublished">
            {{ t(`导出 v${current.publishedVersion}`, `Export v${current.publishedVersion}`) }}
          </button>
          <button id="admin-check" type="button" :disabled="busy" @click="check">{{ t('校验', 'Check') }}</button>
          <button id="admin-save" type="button" :disabled="busy || (!dirty && draft.revision > 0)" @click="save">{{ t('保存草稿', 'Save draft') }}</button>
          <button id="admin-publish" type="button" class="primary" :disabled="busy || dirty || !draft.revision" @click="publish">
            {{ t(`发布 v${draft.version}`, `Publish v${draft.version}`) }}
          </button>
        </div>

        <div v-if="report" id="admin-report" role="status">
          <p :class="report.ok ? 'passed' : 'field-error'">
            {{ report.ok ? t('校验通过，可以发布。', 'All checks pass.') : report.error }}
          </p>
          <ul v-if="report.fixtures.length" class="checks">
            <li v-for="item in report.fixtures" :key="`${item.caseId}/${item.fixtureId}`" :class="{ 'field-error': !item.ok }">
              <span>{{ item.ok ? '✓' : '✗' }} {{ item.caseId }} / {{ item.fixtureId }}</span>
              <span>{{ item.expectedVerdict }}{{ item.ok ? '' : ` → ${item.actualVerdict} ${item.actualFailures.join(', ')}` }}
                {{ item.expectedScore !== null && !item.ok ? ` · ${item.actualScore}` : '' }}</span>
            </li>
          </ul>
        </div>

        <details v-if="preview">
          <summary>{{ t('预览说明', 'Preview') }}</summary>
          <h3>{{ preview.title }}</h3>
          <p class="case-text">{{ preview.description }}</p>
        </details>
      </div>
    </div>
  </section>
</template>

<style scoped>
.admin-layout { display: grid; grid-template-columns: minmax(12rem, 1fr) minmax(0, 3fr); gap: var(--space-5); align-items: start; }
.admin-list { list-style: none; padding: 0; margin: 0 0 var(--space-4); display: grid; gap: var(--space-2); }
.admin-list li { display: grid; gap: var(--space-1); }
.admin-list button { text-align: left; }
.admin-list button[aria-current='true'] { border-color: var(--color-primary); color: var(--color-primary); }
.inline { display: flex; flex-wrap: wrap; gap: var(--space-2); align-items: center; margin-bottom: var(--space-3); }
.inline input, .inline select { font: inherit; padding: var(--space-2); border: 1px solid var(--color-line); border-radius: var(--radius-control); background: var(--color-field); color: inherit; }
#admin-content { font-family: var(--font-family-mono, ui-monospace, monospace); font-size: var(--font-size-message); }
.passed { color: var(--color-success-text); }
@media (max-width: 48rem) {
  .admin-layout { grid-template-columns: minmax(0, 1fr); }
}
</style>
