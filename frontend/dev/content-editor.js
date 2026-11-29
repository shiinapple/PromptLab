// 题目内容编辑器（仅开发）。通过 content-editor-plugin.ts 读写 content/problems。
const LABELS = {
  'i18n/zh-CN.json': '中文题面（zh-CN）',
  'i18n/en.json': 'English 题面（en）',
  'problem.json': '题目定义 problem.json',
  'schema.json': '输出 Schema',
};

const state = {
  problems: [],
  sel: null, // { id, version, file, ver }
  doc: null, // i18n 文件解析后的对象
  loaded: '', // 最近一次读取或保存的原文
  confirmed: false,
};

const $ = (selector) => document.querySelector(selector);

function el(tag, className, text) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
}

async function api(path, options) {
  const res = await fetch(`/__content${path}`, options);
  const data = await res.json().catch(() => ({}));
  if (!res.ok) {
    const error = new Error(data.error || res.statusText);
    error.status = res.status;
    throw error;
  }
  return data;
}

function labelOf(file) {
  if (LABELS[file]) return LABELS[file];
  if (file.startsWith('cases/')) return `公开用例 ${file.slice(6, -5)}`;
  if (file.startsWith('fixtures/')) return `Fixtures ${file.slice(9, -5)}`;
  return file;
}

function isI18n(file) {
  return file.startsWith('i18n/');
}

function isDirty() {
  return state.sel !== null && currentText() !== state.loaded;
}

function confirmDiscard() {
  return !isDirty() || confirm('有未保存的修改，确定要切换吗？');
}

window.addEventListener('beforeunload', (event) => {
  if (isDirty()) {
    event.preventDefault();
    event.returnValue = '';
  }
});

async function loadList() {
  const data = await api('/list');
  state.problems = data.problems;
  renderNav();
}

function renderNav() {
  const nav = $('#nav');
  nav.replaceChildren();
  for (const problem of state.problems) {
    const group = el('section', 'problem');
    group.append(el('h2', '', `题目 ${problem.id}`));
    for (const ver of problem.versions) {
      const head = el('div', 'version');
      head.append(el('span', '', `v${ver.version}`));
      head.append(el('span', ver.published ? 'badge live' : 'badge', ver.published ? '线上版本' : '草稿'));
      group.append(head);
      for (const file of ver.files) {
        const button = el('button', 'file', labelOf(file));
        button.type = 'button';
        const active = state.sel && state.sel.id === problem.id && state.sel.version === ver.version && state.sel.file === file;
        button.setAttribute('aria-current', String(Boolean(active)));
        button.addEventListener('click', () => choose(problem.id, ver, file));
        group.append(button);
      }
    }
    nav.append(group);
  }
}

async function choose(id, ver, file) {
  if (!confirmDiscard()) return;
  const data = await api(`/file?path=${encodeURIComponent(`${id}/v${ver.version}/${file}`)}`);
  state.sel = { id, version: ver.version, file, ver };
  state.loaded = data.content;
  state.doc = isI18n(file) ? JSON.parse(data.content) : null;
  state.confirmed = false;
  renderNav();
  renderMain();
}

function currentText() {
  if (!state.sel) return '';
  if (!state.doc) return $('#raw')?.value ?? state.loaded;
  const doc = structuredClone(state.doc);
  doc.title = $('#f-title').value;
  doc.description = $('#f-desc').value;
  doc.defaultSlots = { ...doc.defaultSlots, [state.sel.ver.slot.name]: $('#f-tpl').value };
  return `${JSON.stringify(doc, null, 2)}\n`;
}

function renderMain() {
  const main = $('#main');
  main.replaceChildren();
  if (!state.sel) {
    main.append(el('p', 'empty', '从左侧选择一个文件。'));
    return;
  }
  const { id, version, file, ver } = state.sel;
  const path = `${id}/v${version}/${file}`;
  main.append(el('p', 'crumb', path));
  main.append(el('h2', 'title', labelOf(file)));

  if (ver.published) {
    const notice = el('div', 'notice');
    notice.append(
      el('div', '', `这是线上版本 v${version}（releases.json）。保存会改变正在使用的题目内容，并同步更新 hashes.json。`),
    );
    const label = el('label');
    const box = el('input');
    box.type = 'checkbox';
    box.id = 'confirm-pub';
    box.addEventListener('change', () => {
      state.confirmed = box.checked;
      updateControls();
    });
    label.append(box, el('span', '', '我确认要修改线上版本'));
    notice.append(label);
    main.append(notice);
  }

  if (state.doc) {
    main.append(i18nForm(ver));
    renderChips(ver);
  } else {
    main.append(rawEditor());
  }

  const actions = el('div', 'actions');
  const save = el('button', 'btn primary', '保存');
  save.id = 'save';
  save.type = 'button';
  save.addEventListener('click', save_);
  const revert = el('button', 'btn', '还原');
  revert.type = 'button';
  revert.addEventListener('click', () => renderMain());
  const status = el('span', 'status');
  status.id = 'status';
  actions.append(save, revert, status);
  main.append(actions);
  updateControls();
}

function i18nForm(ver) {
  const doc = state.doc;
  const form = el('div');
  form.append(field('标题 title', 'input', 'f-title', doc.title));
  form.append(field('题目描述 description', 'textarea', 'f-desc', doc.description, 4));

  const tpl = field(`默认模板 defaultSlots.${ver.slot.name}`, 'textarea', 'f-tpl', doc.defaultSlots?.[ver.slot.name] ?? '', 6);
  tpl.querySelector('textarea').classList.add('mono');

  const chips = el('div', 'chips');
  chips.id = 'chips';
  const note = el('p', 'status', '模板中必须且只能包含以下变量（来自 problem.json）：');
  form.append(tpl, note, chips);
  const area = tpl.querySelector('textarea');
  area.addEventListener('input', () => {
    renderChips(ver);
    updateControls();
  });
  for (const input of form.querySelectorAll('input, textarea')) {
    if (input !== area) input.addEventListener('input', updateControls);
  }
  return form;
}

function renderChips(ver) {
  const chips = $('#chips');
  if (!chips) return;
  chips.replaceChildren();
  const template = $('#f-tpl').value;
  const found = new Set([...template.matchAll(/\{\{([a-zA-Z][a-zA-Z0-9_]*)\}\}/g)].map((m) => m[1]));
  const required = ver.slot.requiredVariables;
  if (required.length === 0) {
    chips.append(el('span', 'chip', '（无必需变量）'));
  }
  for (const name of required) {
    chips.append(el('span', found.has(name) ? 'chip ok' : 'chip missing', `{{${name}}}`));
  }
  const extra = [...found].filter((name) => !required.includes(name));
  for (const name of extra) {
    chips.append(el('span', 'chip missing', `{{${name}}} 未在 problem.json 声明`));
  }
}

function rawEditor() {
  const wrap = el('div');
  const area = el('textarea', 'mono');
  area.id = 'raw';
  area.rows = 22;
  area.spellcheck = false;
  area.value = state.loaded;
  area.addEventListener('input', updateControls);
  const tools = el('div', 'actions');
  tools.style.marginTop = '0';
  const format = el('button', 'btn', '格式化 JSON');
  format.type = 'button';
  format.addEventListener('click', () => {
    try {
      area.value = `${JSON.stringify(JSON.parse(area.value), null, 2)}\n`;
      updateControls();
    } catch (error) {
      setStatus(`无法格式化：${error.message}`, 'err');
    }
  });
  tools.append(format);
  wrap.append(area, tools);
  return wrap;
}

function field(labelText, type, id, value, rows = 1) {
  const label = el('label', 'field');
  label.append(el('span', '', labelText));
  const input = el(type === 'input' ? 'input' : 'textarea');
  if (type === 'input') input.type = 'text';
  input.id = id;
  if (type !== 'input') input.rows = rows;
  input.value = value ?? '';
  input.setAttribute('aria-label', labelText);
  label.append(input);
  return label;
}

function setStatus(message, kind = '') {
  const status = $('#status');
  if (!status) return;
  status.textContent = message;
  status.className = kind ? `status ${kind}` : 'status';
}

function updateControls() {
  const save = $('#save');
  if (!save) return;
  const dirty = isDirty();
  const needsConfirm = state.sel?.ver.published;
  save.disabled = !dirty || (needsConfirm && !state.confirmed);
  if (!state.doc && $('#raw')) {
    try {
      JSON.parse($('#raw').value);
      setStatus(dirty ? '有未保存的修改' : '', dirty ? 'dirty' : '');
    } catch (error) {
      setStatus(`JSON 格式错误：${error.message}`, 'err');
    }
  } else {
    setStatus(dirty ? '有未保存的修改' : '', dirty ? 'dirty' : '');
  }
}

async function save_() {
  const { id, version, file, ver } = state.sel;
  const content = currentText();
  if (!state.doc) {
    try {
      JSON.parse(content);
    } catch (error) {
      setStatus(`JSON 格式错误：${error.message}`, 'err');
      return;
    }
  }
  try {
    const data = await api('/file', {
      method: 'PUT',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({ path: `${id}/v${version}/${file}`, content, confirmPublished: state.confirmed }),
    });
    state.loaded = content;
    if (state.doc) state.doc = JSON.parse(content);
    updateControls();
    setStatus(`已保存，hash 已更新为 ${data.hash.slice(0, 12)}…。请重启后端使内容生效。`, 'ok');
  } catch (error) {
    setStatus(`保存失败：${error.message}`, 'err');
  }
}

document.addEventListener('keydown', (event) => {
  if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 's') {
    event.preventDefault();
    if (!$('#save')?.disabled) save_();
  }
});

loadList().catch((error) => {
  $('#main').replaceChildren(el('p', 'notice', `无法读取题目列表：${error.message}`));
});
