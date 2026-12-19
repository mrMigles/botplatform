import { CodeEditor, highlight } from './editor.js';
import { browseCatalog, publishTemplate } from './catalog.js';
import { showStats } from './stats.js';

const $ = id => document.getElementById(id);
const esc = s => String(s ?? '').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');

const TEMPLATES = {
  js: "// Скрипт v2: обработчики on.*, every, cron. Ctrl+Space — подсказки, Ctrl+S — сохранить\non.text('привет', m => {\n  m.reply(`И тебе привет, ${m.from.firstName}!`)\n})\n",
  groovy: 'script().when(message.text.eqic("привет")).then(message.reply(text("И тебе привет, ").add(message.user)))\n',
};
const STATUS = {
  active: ['', 'активен'], scheduled: ['scheduled', 'по расписанию'], disabled: ['disabled', 'выключен'],
  broken: ['broken', 'ошибка загрузки'], new: ['unsaved', 'новый'],
};
const SYMBOLS = ['(', ')', '{', '}', '[', ']', '=>', '.', "'", '`', ';', ':', '=', '/', '$', '!'];

const state = {
  full: localStorage.getItem('bp.full') === '1',
  me: null, chatId: null, scripts: [], current: null, dirty: false, examples: null,
  validateTimer: null, validation: null, resetPlayground: false, view: 'list', docsLoaded: false,
};

// ------------------------------------------------------------------ api

class AuthError extends Error {}

async function api(method, path, body) {
  const response = await fetch('/api' + path, {
    method,
    credentials: 'same-origin',
    headers: Object.assign({ 'Accept': 'application/json' },
      method !== 'GET' ? { 'Content-Type': 'application/json', 'X-BP-CSRF': '1' } : {}),
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  if (response.status === 401) throw new AuthError('unauthorized');
  if (response.status === 204) return null;
  const data = await response.json().catch(() => ({}));
  if (!response.ok) {
    const error = new Error(data.error || `Ошибка ${response.status}`);
    error.data = data;
    throw error;
  }
  return data;
}

function toast(text, kind = '') {
  const el = document.createElement('div');
  el.className = 'toast ' + kind;
  el.textContent = text;
  $('toasts').append(el);
  setTimeout(() => el.remove(), 3200);
}

function modal(title, bodyHtml, { small = false, actions = [] } = {}) {
  return new Promise(resolve => {
    const overlay = document.createElement('div');
    overlay.className = 'overlay';
    overlay.innerHTML = `<div class="modal${small ? ' small' : ''}" role="dialog" aria-modal="true">
      <div class="modal-head"><h2>${esc(title)}</h2><button class="btn btn-ghost btn-icon" data-close type="button" aria-label="Закрыть">✕</button></div>
      <div class="modal-body">${bodyHtml}
        ${actions.length ? `<div class="actions-row">${actions.map((a, i) => `<button class="btn ${a.cls || ''}" data-action="${i}" type="button">${esc(a.label)}</button>`).join(' ')}</div>` : ''}
      </div></div>`;
    const close = value => { overlay.remove(); document.removeEventListener('keydown', onKey); resolve(value); };
    const onKey = e => { if (e.key === 'Escape') close(null); };
    overlay.addEventListener('click', e => {
      if (e.target === overlay || e.target.closest('[data-close]')) close(null);
      const action = e.target.closest('[data-action]');
      if (action) close(actions[Number(action.dataset.action)].value);
      const custom = e.target.closest('[data-value]');
      if (custom) close(custom.dataset.value);
    });
    document.addEventListener('keydown', onKey);
    document.body.append(overlay);
    overlay.querySelector('.actions-row .btn-primary, .actions-row .btn')?.focus();
  });
}

const confirmDialog = (title, text, label = 'Да', cls = 'btn-primary') =>
  modal(title, `<p>${esc(text)}</p>`, { small: true, actions: [{ label: 'Отмена', value: false }, { label, value: true, cls }] });

// ------------------------------------------------------------------ editor

const editor = new CodeEditor($('editor'), {
  onChange: () => { refreshDirty(); scheduleValidation(); },
  onSave: () => save(),
  onRun: () => runCurrent(),
  onSuggestions: (items, accept) => renderAccessory(items, accept),
});

function renderAccessory(items = [], accept = null) {
  const bar = $('accessory');
  bar.innerHTML = '';
  items.slice(0, 8).forEach(item => {
    const b = document.createElement('button');
    b.type = 'button';
    b.className = 'suggest';
    b.textContent = item.label;
    b.addEventListener('mousedown', e => e.preventDefault());
    b.addEventListener('click', () => accept(item));
    bar.append(b);
  });
  SYMBOLS.forEach(symbol => {
    const b = document.createElement('button');
    b.type = 'button';
    b.textContent = symbol;
    b.addEventListener('mousedown', e => e.preventDefault());
    b.addEventListener('click', () => editor.insert(symbol));
    bar.append(b);
  });
  const tab = document.createElement('button');
  tab.type = 'button';
  tab.textContent = '⇥';
  tab.addEventListener('mousedown', e => e.preventDefault());
  tab.addEventListener('click', () => editor.insert('  '));
  bar.append(tab);
}

function markDirty(dirty) {
  state.dirty = dirty;
  $('saveBtn').disabled = !dirty && !!state.current?.id;
  updateStatus();
}

/** Dirty means different from what was loaded or saved, not merely "new". */
function refreshDirty() {
  const b = state.baseline || {};
  markDirty(editor.value !== b.source || $('scriptName').value !== b.name
    || $('scriptFeature').value !== b.feature);
}

function setBaseline() {
  state.baseline = { source: editor.value, name: $('scriptName').value, feature: $('scriptFeature').value };
  refreshDirty();
}

function updateStatus() {
  const s = state.current;
  let key = s?.id ? s.status : 'new';
  if (state.dirty && s?.id) key = 'new';
  const [cls, text] = STATUS[key] || STATUS.active;
  $('statusDot').className = 'dot ' + cls;
  $('statusText').textContent = state.dirty && s?.id ? 'не сохранён' : s?.catalogId ? 'копия' : text;
}

function scheduleValidation() {
  clearTimeout(state.validateTimer);
  state.validateTimer = setTimeout(validate, 450);
}

async function validate() {
  if (!state.chatId) return;
  const source = editor.value;
  if (!source.trim()) { showDiag(null); return; }
  try {
    const result = await api('POST', '/validate', { chatId: state.chatId, engine: state.current.engine, source });
    if (source !== editor.value) return;
    state.validation = result;
    showDiag(result);
  } catch (e) {
    if (e instanceof AuthError) return showLogin();
  }
}

function showDiag(result) {
  const diag = $('diag');
  if (!result) {
    diag.className = 'diag';
    diag.innerHTML = '<span class="msg">Начните писать код — проверка идёт на лету</span>';
    editor.setErrorLine(null);
    return;
  }
  if (result.ok) {
    diag.className = 'diag ok';
    diag.innerHTML = `<span class="msg">Компилируется</span><span class="triggers">${(result.triggers || [])
      .map(t => `<span class="trigger">${esc(t)}</span>`).join('')}</span>`;
    editor.setErrorLine(null);
  } else {
    diag.className = 'diag error';
    const first = String(result.error || '').split('\n')[0].replace(/\s*\(строка \d+\)$/, '');
    diag.innerHTML = `<span class="msg" title="${esc(result.error)}">${result.line ? `Строка ${result.line}: ` : ''}${esc(first)}</span>`
      + (state.me?.aiEnabled ? '<button class="btn btn-ai small" type="button" data-ai-fix>🛠 Исправить с ИИ</button>' : '');
    state.lastProblem = 'Compilation error: ' + result.error;
    editor.setErrorLine(result.line);
  }
}

// ------------------------------------------------------------------ scripts

async function loadScripts() {
  if (!state.chatId) return;
  state.scripts = await api('GET', `/chats/${encodeURIComponent(state.chatId)}/scripts`);
  renderList();
  const features = [...new Set(state.scripts.map(s => s.feature).filter(Boolean))];
  $('featureList').innerHTML = features.map(f => `<option value="${esc(f)}">`).join('');
}

/** Triggers not already shown in the generated title. */
function subTriggers(s) {
  const list = s.triggers || [];
  return (s.name ? list : list.slice(1)).join(', ');
}

function renderList() {
  const query = $('search').value.trim().toLowerCase();
  const list = $('scriptList');
  list.classList.toggle('full', state.full);
  $('fullView').setAttribute('aria-pressed', String(state.full));
  const chat = state.me?.chats.find(c => c.id === state.chatId);
  const ownOnly = chat && !chat.admin
    ? '<div class="own-only">👤 Вы видите только свои скрипты. Все скрипты чата видят его администраторы.</div>' : '';
  const filtered = state.scripts.filter(s => !query || [s.title, s.name, s.feature, s.source, s.id]
    .some(v => (v || '').toLowerCase().includes(query)));
  if (!filtered.length) {
    list.innerHTML = ownOnly + `<div class="empty">${state.scripts.length ? 'Ничего не найдено' : (ownOnly ? 'У вас пока нет скриптов в этом чате.' : 'В этом чате пока нет скриптов.') + '<br>Создайте новый или возьмите пример.'}</div>`;
    return;
  }
  const groups = new Map();
  filtered.forEach(s => {
    const key = s.feature || '';
    if (!groups.has(key)) groups.set(key, []);
    groups.get(key).push(s);
  });
  const keys = [...groups.keys()].sort((a, b) => (a === '') - (b === '') || a.localeCompare(b));
  list.innerHTML = ownOnly + keys.map(key => `
    <div class="group-title">${key ? '📦 ' + esc(key) : 'Без группы'}<span class="count">${groups.get(key).length}</span></div>
    ${groups.get(key).map(s => `
      <button class="script-item${state.current?.id === s.id ? ' active' : ''}" data-id="${esc(s.id)}" type="button">
        <span class="dot ${STATUS[s.status]?.[0] || ''}"></span>
        <span class="name">${esc(s.title)}${(state.full ? (s.triggers || []).join(', ') : subTriggers(s)) ? `<span class="sub">🎯 ${esc(state.full ? (s.triggers || []).join(', ') : subTriggers(s))}</span>` : ''}${state.full ? `<span class="preview">${esc((s.source || '').trim().slice(0, 300))}</span>` : ''}</span>
        <span class="meta"><span class="badge ${esc(s.engine)}">${s.engine === 'js' ? 'JS' : 'v1'}</span>
          ${s.executions ? ` ⚡${s.executions}` : ''}${s.errors ? ` ❗${s.errors}` : ''}${s.legacyUnsafe ? ' ⚠️' : ''}</span>
      </button>`).join('')}`).join('');
}

async function guardDirty() {
  if (!state.dirty) return true;
  const choice = await modal('Несохранённые изменения', '<p>Сохранить изменения в текущем скрипте?</p>', {
    small: true, actions: [{ label: 'Отмена', value: 'cancel' }, { label: 'Не сохранять', value: 'drop' },
      { label: 'Сохранить', value: 'save', cls: 'btn-primary' }],
  });
  if (choice === 'save') return save();
  return choice === 'drop';
}

async function openScript(id) {
  if (state.current?.id === id) { setView('code'); return; }
  if (!(await guardDirty())) return;
  const script = state.scripts.find(s => s.id === id) || await api('GET', `/scripts/${encodeURIComponent(id)}`);
  loadIntoEditor(script);
  setHash();
  setView('code');
}

function loadIntoEditor(script) {
  state.current = { ...script };
  $('scriptName').value = script.name || '';
  $('scriptFeature').value = script.feature || '';
  setEngineButtons(script.engine, !!script.id);
  editor.setLanguage(script.engine === 'groovy' ? 'groovy' : 'js');
  editor.value = script.source || '';
  setBaseline();
  renderList();
  validate();
  if (script.loadError) showDiag({ ok: false, error: script.loadError });
  $('moreBtn').disabled = !script.id;
}

function setEngineButtons(engine, locked) {
  document.querySelectorAll('#engineSwitch button').forEach(b => {
    b.classList.toggle('active', b.dataset.engine === engine);
    b.disabled = locked && b.dataset.engine !== engine;
  });
}

async function newScript(example) {
  if (!(await guardDirty())) return;
  const engine = example?.engine || 'js';
  loadIntoEditor({
    id: null, engine, catalogId: example?.catalogId, name: example?.title || '', feature: '',
    source: example?.source || TEMPLATES[engine], status: 'new',
  });
  setHash();
  setView('code');
  editor.focus();
}

async function save() {
  const s = state.current;
  if (!s || !state.chatId) return false;
  const body = { catalogId: s.catalogId, engine: s.engine, source: editor.value, name: $('scriptName').value, feature: $('scriptFeature').value };
  try {
    const saved = s.id
      ? await api('PUT', `/scripts/${encodeURIComponent(s.id)}`, body)
      : await api('POST', `/chats/${encodeURIComponent(state.chatId)}/scripts`, body);
    state.current = saved;
    setBaseline();
    $('moreBtn').disabled = false;
    setEngineButtons(saved.engine, true);
    await loadScripts();
    setHash();
    toast('Сохранено — скрипт уже работает в чате', 'good');
    return true;
  } catch (e) {
    if (e instanceof AuthError) { showLogin(); return false; }
    if (e.data?.line) editor.setErrorLine(e.data.line);
    showDiag({ ok: false, error: e.message, line: e.data?.line });
    toast(e.message, 'bad');
    return false;
  }
}

async function toggleEnabled() {
  const s = state.current;
  if (!s?.id) return;
  const updated = await api('POST', `/scripts/${encodeURIComponent(s.id)}/enabled`, { enabled: !s.enabled });
  state.current = { ...state.current, ...updated, source: state.current.source };
  updateStatus();
  await loadScripts();
  toast(updated.enabled ? 'Скрипт включён' : 'Скрипт выключен');
}

async function deleteCurrent() {
  const s = state.current;
  if (!s?.id) return;
  if (!(await confirmDialog('Удалить скрипт?', `«${s.name || s.title}» переместится в корзину на 30 дней. Восстановить можно командой /trash в чате.`, 'Удалить', 'btn-danger'))) return;
  await api('DELETE', `/scripts/${encodeURIComponent(s.id)}`);
  state.dirty = false;
  state.current = null;
  await loadScripts();
  newScript();
  toast('В корзине на 30 дней. Восстановление — /trash в чате.');
}

function download() {
  const s = state.current;
  const blob = new Blob([editor.value], { type: 'text/plain' });
  const a = document.createElement('a');
  a.href = URL.createObjectURL(blob);
  a.download = `${(s?.name || 'script').replace(/[^\wа-яё-]+/gi, '_')}.${s?.engine === 'groovy' ? 'groovy' : 'js'}`;
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 1000);
}

function showMenu(anchor, items) {
  document.querySelector('.menu')?.remove();
  const menu = document.createElement('div');
  menu.className = 'menu';
  items.forEach(([label, action, disabled]) => {
    const b = document.createElement('button');
    b.type = 'button';
    b.textContent = label;
    b.disabled = !!disabled;
    b.addEventListener('click', () => { menu.remove(); action(); });
    menu.append(b);
  });
  document.body.append(menu);
  const rect = anchor.getBoundingClientRect();
  menu.style.top = (rect.bottom + 6) + 'px';
  menu.style.left = Math.max(8, Math.min(rect.right - menu.offsetWidth, innerWidth - menu.offsetWidth - 8)) + 'px';
  setTimeout(() => document.addEventListener('click', function close(e) {
    if (!menu.contains(e.target)) { menu.remove(); document.removeEventListener('click', close); }
  }), 0);
}

// ------------------------------------------------------------------ playground

const chatLog = $('chatLog');

function bubble(cls, html) {
  const el = document.createElement('div');
  el.className = 'bubble ' + cls;
  el.innerHTML = html;
  chatLog.append(el);
  chatLog.scrollTop = chatLog.scrollHeight;
  return el;
}

/** Telegram HTML from the script, rendered safely: escape everything, re-enable a few tags. */
function telegramHtml(text, isHtml) {
  const escaped = esc(text);
  if (!isHtml) return escaped;
  return escaped.replace(/&lt;(\/?)(b|i|u|s|code|pre|strong|em)&gt;/g, '<$1$2>')
    .replace(/&lt;a href=&quot;[^&]*&quot;&gt;/g, '<u>').replace(/&lt;\/a&gt;/g, '</u>');
}

function renderActions(result) {
  (result.actions || []).forEach(a => {
    const quote = a.replyTo ? `<span class="quote">↩ ответ на #${esc(a.replyTo)}</span>` : '';
    switch (a.type) {
      case 'send': {
        const el = bubble('bot', quote + telegramHtml(a.text, a.html));
        if (a.buttons?.length) {
          const box = document.createElement('div');
          box.className = 'bubble-buttons';
          a.buttons.forEach(row => {
            const r = document.createElement('div');
            r.className = 'row';
            row.forEach(btn => {
              const b = document.createElement('button');
              b.type = 'button';
              b.textContent = btn.text + (btn.url ? ' ↗' : '');
              b.addEventListener('click', () => btn.url ? toast('Ссылка: ' + btn.url)
                : send({ type: 'callback', data: btn.data, message_text: a.text }, `нажата кнопка «${btn.text}»`));
              r.append(b);
            });
            box.append(r);
          });
          el.append(box);
        }
        break;
      }
      case 'edit': bubble('bot', `<span class="kind">✏️ изменено сообщение #${esc(a.messageId)}</span>${telegramHtml(a.text, a.html)}`); break;
      case 'delete': bubble('system', `🗑 удалено сообщение #${esc(a.messageId)}`); break;
      case 'answer_callback': bubble('system', `💬 всплывающее: ${esc(a.text || '(пусто)')}`); break;
      case 'sticker': case 'sticker_from_set': bubble('bot', quote + `<span class="kind">🎨 стикер</span>${esc(a.text)}`); break;
      case 'dice': bubble('bot', `<span class="kind">бросок</span>${esc(a.text)}`); break;
      case 'pin': bubble('system', `📌 закреплено #${esc(a.messageId)}`); break;
      case 'set_title': bubble('system', `🏷 название чата: ${esc(a.text)}`); break;
      case 'forward': bubble('system', `↪ переслано #${esc(a.messageId)}`); break;
      default: bubble('bot', quote + `<span class="kind">${esc(a.type.replace('send_', ''))}</span>${esc(a.text)}`);
    }
  });
}

async function send(event, label) {
  if (!state.current) return;
  if (state.current.engine === 'groovy') {
    bubble('system', 'Тест-прогон доступен для скриптов JS v2. Для Groovy работает проверка компиляции.');
    return;
  }
  if (label) bubble('user', esc(label));
  event.from = event.from || { id: state.me.id, first_name: state.me.name.split(' ')[0] || 'Я', username: 'me' };
  try {
    const result = await api('POST', `/chats/${encodeURIComponent(state.chatId)}/playground`,
      { source: editor.value, event, reset: state.resetPlayground });
    state.resetPlayground = false;
    if (result.error && result.ok === false && !result.actions) {
      bubble('error', esc(result.error));
      return;
    }
    renderActions(result);
    if (result.logs?.length) bubble('logs', esc(result.logs.join('\n'))).className = 'logs';
    if (result.error) {
      bubble('error', esc(result.error) + (state.me?.aiEnabled
        ? '<br><button class="btn btn-ai small" type="button" data-ai-fix>🛠 Исправить с ИИ</button>' : ''));
      state.lastProblem = `Runtime error when the chat sent ${JSON.stringify(event)}: ${result.error}`
        + (result.logs?.length ? '\nlog:\n' + result.logs.join('\n') : '');
    }
    else if (!result.handled) bubble('system', 'скрипт не отреагировал');
    else if (!result.actions.length) bubble('system', `обработано без ответа · ${result.millis} мс`);
    const store = result.store && Object.keys(result.store).length ? result.store : null;
    $('storeView').classList.toggle('hidden', !store);
    if (store) $('storeView').textContent = 'store: ' + JSON.stringify(store);
  } catch (e) {
    if (e instanceof AuthError) return showLogin();
    bubble('error', esc(e.message));
  }
}

function runCurrent() {
  const text = $('chatText').value.trim() || guessTestMessage();
  $('chatText').value = '';
  setView('test');
  send({ type: 'message', text }, text);
}

function guessTestMessage() {
  const src = editor.value;
  const command = /on\.command\(\s*\[?\s*['"`]([\w]+)/.exec(src);
  if (command) return '/' + command[1];
  const text = /on\.text\(\s*\[?\s*['"`]([^'"`]+)/.exec(src);
  if (text) return text[1];
  return 'привет';
}

// ------------------------------------------------------------------ examples, errors, docs

async function showExamples() {
  state.examples = state.examples || await api('GET', '/examples');
  const categories = [...new Set(state.examples.map(e => e.category))];
  const html = `<div class="examples">${categories.map(c => `<h3 class="category-title">${esc(c)}</h3>${state.examples
    .filter(e => e.category === c).map(e => `
      <div class="example">
        <h3>${esc(e.title)} <span class="badge ${esc(e.engine)}">${e.engine === 'js' ? 'JS' : 'v1'}</span></h3>
        <p>${esc(e.description)}</p>
        <pre>${highlight(e.source, e.engine === 'groovy' ? 'groovy' : 'js').replace(/class="ln"/g, 'class="ln-plain"')}</pre>
        <button class="btn btn-primary" data-value="${esc(e.id)}" type="button">Открыть в редакторе</button>
      </div>`).join('')}`).join('')}</div>`;
  const id = await modal('📚 Примеры скриптов', html);
  const example = state.examples.find(e => e.id === id);
  if (example) newScript(example);
}

async function loadErrors() {
  const body = $('tab-errors');
  body.innerHTML = '<div class="empty">Загрузка…</div>';
  const errors = await api('GET', `/chats/${encodeURIComponent(state.chatId)}/errors`);
  if (!errors.length) { body.innerHTML = '<div class="empty">Ошибок нет 🎉</div>'; return; }
  body.innerHTML = errors.map(e => `<div class="error-item">
      <div class="when">${new Date(e.at).toLocaleString('ru-RU')} · #${esc(e.scriptId)} ${esc(e.title || '')}</div>
      <div class="what">${esc(e.message)}</div>
      ${state.scripts.some(s => s.id === e.scriptId) ? `<button class="btn" data-open="${esc(e.scriptId)}" type="button">Открыть скрипт</button>
        ${state.me?.aiEnabled ? `<button class="btn btn-ai small" data-fix-error="${esc(e.scriptId)}" data-message="${esc(e.message)}" type="button">🛠 Исправить с ИИ</button>` : ''}` : ''}
    </div>`).join('');
}

function markdownLite(text) {
  return text.split('\n').map(line => {
    const inline = s => esc(s).replace(/`([^`]+)`/g, '<code>$1</code>');
    if (line.startsWith('## ')) return `<h2>${inline(line.slice(3))}</h2>`;
    if (line.startsWith('- ')) return `<li>${inline(line.slice(2))}</li>`;
    if (!line.trim()) return '';
    return `<p>${inline(line)}</p>`;
  }).join('').replace(/(<li>.*?<\/li>)+/g, m => `<ul>${m}</ul>`);
}

async function loadDocs() {
  if (state.docsLoaded) return;
  const docs = await api('GET', '/docs');
  $('docs').innerHTML = `
    <h2>Горячие клавиши</h2>
    <ul><li><span class="kbd">Ctrl+S</span> сохранить · <span class="kbd">Ctrl+Enter</span> тест · <span class="kbd">Ctrl+Space</span> подсказки · <span class="kbd">Ctrl+/</span> комментарий</li></ul>
    ${markdownLite(docs.js)}
    <h2>Groovy v1</h2><p>Классический DSL: <code>script().when(условие).then(действие)</code>. Подробная справка — команда <code>/script</code> в чате.</p>`;
  state.docsLoaded = true;
}

function selectTab(tab) {
  document.querySelectorAll('.tab').forEach(t => t.classList.toggle('active', t.dataset.tab === tab));
  ['test', 'errors', 'docs'].forEach(name => $('tab-' + name).classList.toggle('hidden', name !== tab));
  if (tab === 'errors') loadErrors().catch(handleError);
  if (tab === 'docs') loadDocs().catch(handleError);
}

function setView(view) {
  state.view = view;
  $('workspace').dataset.view = view;
  document.querySelectorAll('#mobileNav button').forEach(b => b.classList.toggle('active', b.dataset.view === view));
  if (view === 'test' || view === 'docs') selectTab(view);
}

// ------------------------------------------------------------------ AI

const AI_IDEAS = [
  'отвечай «и тебе привет» на привет и шли случайный стикер',
  '/quiz — викторина по столицам с кнопками и таблицей лидеров',
  'каждый будний день в 10:00 по Москве пиши «доброе утро»',
  'приветствуй новых участников по имени',
  '/usd — курс доллара к рублю',
  'удаляй сообщения со ссылками на казино и предупреждай автора',
];
const AI_STEPS = ['🧠 Пишу скрипт…', '🧪 Прогоняю тесты на тестовом чате…', '🛠 Исправляю найденные ошибки…',
  '🔁 Проверяю ещё раз…', '✨ Почти готово…'];

async function aiRun(body) {
  const overlay = document.createElement('div');
  overlay.className = 'overlay';
  overlay.innerHTML = `<div class="modal small"><div class="modal-body"><div class="ai-progress">
    <div class="spinner"></div><b>ИИ работает над скриптом</b><div class="step">${AI_STEPS[0]}</div>
    <div class="hint">Обычно 20–90 секунд. Код проверяется тестами до того, как попадёт к вам.</div></div></div></div>`;
  document.body.append(overlay);
  let step = 0;
  const timer = setInterval(() => {
    step = Math.min(step + 1, AI_STEPS.length - 1);
    overlay.querySelector('.step').textContent = AI_STEPS[step];
  }, 9000);
  try {
    return await api('POST', `/chats/${encodeURIComponent(state.chatId)}/ai`, body);
  } finally {
    clearInterval(timer);
    overlay.remove();
  }
}

async function aiDialog(mode) {
  const edit = mode === 'edit';
  const html = `<form class="ai-form" id="aiForm">
    <textarea class="input" id="aiPrompt" maxlength="2000" placeholder="${edit
      ? 'Что изменить в текущем скрипте? Например: добавь кнопку «ещё вопрос»'
      : 'Опишите, что должен делать бот: на какие сообщения реагировать, что отвечать, какие кнопки, расписание…'}"></textarea>
    ${edit ? '' : `<div class="chips">${AI_IDEAS.map(i => `<button class="chip" type="button" data-idea="${esc(i)}">${esc(i)}</button>`).join('')}</div>`}
    <div class="hint">${state.me.aiModel ? 'Модель: ' + esc(state.me.aiModel) + ' · ' : ''}результат откроется в редакторе — проверьте и сохраните.</div>
    <div class="actions-row"><button class="btn btn-ai" type="submit">${edit ? '🧠 Изменить' : '🧠 Сгенерировать'}</button></div>
  </form>`;
  const overlayPromise = modal(edit ? '🧠 Изменить скрипт с ИИ' : '🧠 Новая фича с ИИ', html);
  const form = document.getElementById('aiForm');
  const prompt = document.getElementById('aiPrompt');
  prompt.focus();
  form.addEventListener('click', e => {
    const idea = e.target.closest('[data-idea]');
    if (idea) { prompt.value = idea.dataset.idea; prompt.focus(); }
  });
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const text = prompt.value.trim();
    if (!text) { prompt.focus(); return; }
    form.closest('.overlay').querySelector('[data-close]').click();
    await overlayPromise;
    try {
      const result = await aiRun({ mode, prompt: text, engine: state.current?.engine, source: edit ? editor.value : null });
      showAiResult(result, mode);
    } catch (err) { handleError(err); }
  });
}

async function aiFix(problem) {
  if (!state.current) return;
  try {
    const result = await aiRun({ mode: 'fix', engine: state.current.engine, source: editor.value,
      problem: problem || state.validation?.error || '', prompt: '' });
    showAiResult(result, 'fix');
  } catch (err) { handleError(err); }
}

function testsHtml(tests) {
  if (!tests?.length) return '';
  return `<div class="test-list">${tests.map(t => `<div class="t"><span>${t.passed ? '✅' : '❌'}</span>
    <span>${esc(t.name)}</span>${t.passed ? '' : `<span class="d">${esc(t.details)}</span>`}</div>`).join('')}</div>`;
}

async function showAiResult(result, mode) {
  const scripts = result.scripts || [];
  const intoEditor = (mode === 'fix' || mode === 'edit') && scripts.length === 1 && state.current.engine === 'js';
  if (result.ok && intoEditor) {
    editor.replaceAll(scripts[0].code);
    refreshDirty();
    scheduleValidation();
    setView('code');
    toast(`ИИ ${mode === 'fix' ? 'исправил' : 'изменил'} скрипт за ${result.iterations} попыт. — проверьте и сохраните (Ctrl+Z вернёт как было)`, 'good');
    return;
  }
  const passed = (result.tests || []).filter(t => t.passed).length;
  const html = `<div class="ai-result">
    <div>${result.ok ? '✅' : '⚠️'} <b>${esc(result.feature || 'Фича')}</b> · тесты ${passed}/${(result.tests || []).length} · попыток ${result.iterations}</div>
    ${result.summary ? `<div class="summary">${esc(result.summary)}</div>` : ''}
    ${result.ok ? '' : `<div class="bubble error">${esc(result.error || 'Не удалось добиться прохождения всех тестов. Можно открыть последний вариант и доработать вручную.')}</div>`}
    ${testsHtml(result.tests)}
    ${scripts.map((sc, i) => `<div class="ai-script"><div class="head"><b>${esc(sc.name || 'Скрипт ' + (i + 1))}</b>
      <button class="btn" type="button" data-value="open:${i}">Открыть в редакторе</button></div>
      <pre>${esc(sc.code)}</pre></div>`).join('')}
    ${result.ok && scripts.length ? `<div class="actions-row"><button class="btn btn-ai" type="button" data-value="install">💾 Установить фичу${scripts.length > 1 ? ` (${scripts.length} скр.)` : ''}</button></div>` : ''}
  </div>`;
  const choice = await modal('🧠 Результат ИИ', html);
  if (!choice) return;
  if (choice.startsWith('open:')) {
    const sc = scripts[Number(choice.slice(5))];
    return newScript({ engine: 'js', title: sc.name, source: sc.code }).then(() => {
      $('scriptFeature').value = result.feature || '';
      refreshDirty();
    });
  }
  if (choice === 'install') {
    try {
      let last = null;
      for (const sc of scripts) {
        last = await api('POST', `/chats/${encodeURIComponent(state.chatId)}/scripts`,
          { engine: 'js', source: sc.code, name: sc.name, feature: scripts.length > 1 ? result.feature : (result.feature || null) });
      }
      state.dirty = false;
      await loadScripts();
      if (last) loadIntoEditor(last);
      setHash();
      toast(`Фича «${result.feature}» установлена в чат`, 'good');
    } catch (err) { handleError(err); }
  }
}

// ------------------------------------------------------------------ boot & auth

function showLogin(mini = false) {
  document.body.innerHTML = `<main class="auth-card"><div class="logo">⚡</div>
    <h1>Редактор скриптов</h1>
    ${mini ? '<p>Не удалось подтвердить вход через Telegram. Закройте окно и нажмите «Открыть» в профиле бота ещё раз.</p>' : ''}
    <p>Чтобы войти, нажмите <b>🛠 Редактор</b> под <b>/list</b> в чате или отправьте <b>/web</b> — редактор откроется уже с входом через Telegram. Вход сохраняется на 30 дней.</p></main>`;
  document.body.className = 'auth-page';
}

function handleError(e) {
  if (e instanceof AuthError) showLogin(); else toast(e.message, 'bad');
}

function setHash() {
  const params = new URLSearchParams();
  if (state.chatId) params.set('chat', state.chatId);
  if (state.current?.id) params.set('script', state.current.id);
  history.replaceState(null, '', '#' + params.toString());
}

async function switchChat(chatId) {
  if (!(await guardDirty())) { $('chatSelect').value = state.chatId; return; }
  state.chatId = chatId;
  localStorage.setItem('bp.chat', chatId);
  state.current = null;
  state.resetPlayground = true;
  chatLog.innerHTML = '';
  await loadScripts();
  const first = state.scripts[0];
  if (first) loadIntoEditor(first); else newScript();
  setHash();
  if ($('tab-errors').classList.contains('hidden') === false) loadErrors();
}

// Native Telegram launches the editor with signed initData in the URL fragment.
// Never use the client-supplied user or chat as proof of identity.
async function miniLogin() {
  const params = new URLSearchParams(location.hash.slice(1));
  const data = params.get('tgWebAppData') || window.Telegram?.WebApp?.initData;
  if (!data) return;
  history.replaceState(null, '', location.pathname + location.search);
  // An ordinary link with a copied fragment must not silently switch browser accounts.
  if (!window.TelegramWebviewProxy && !window.external?.notify && !window.Telegram?.WebApp) return;
  try {
    if (window.Telegram?.WebApp) window.Telegram.WebApp.ready();
    else if (window.TelegramWebviewProxy) window.TelegramWebviewProxy.postEvent('web_app_ready', '{}');
    else window.external.notify(JSON.stringify({ eventType: 'web_app_ready', eventData: {} }));
  } catch { /* Older clients may not implement the ready event. */ }
  const response = await fetch('/mini-login', {
    method: 'POST', credentials: 'same-origin', body: data,
    headers: { 'Content-Type': 'application/x-www-form-urlencoded;charset=UTF-8', 'X-BP-CSRF': '1' },
  });
  if (!response.ok) throw new AuthError('mini-login');
}

async function boot() {
  try {
    await miniLogin();
  } catch {
    return showLogin(true);
  }
  try {
    state.me = await api('GET', '/me');
  } catch (e) {
    return handleError(e);
  }
  $('userName').textContent = state.me.name;
  $('statsTop').classList.toggle('hidden', !state.me.botAdmin);
  $('aiCreate').classList.toggle('hidden', !state.me.aiEnabled);
  $('avatar').textContent = (state.me.name || '?').trim()[0].toUpperCase();
  const chats = state.me.chats;
  if (!chats.length) {
    $('workspace').innerHTML = `<div class="welcome"><div class="logo">⚡</div><h1>Нет доступных чатов</h1>
      <p>Отправьте <b>/web</b> в чате, скрипты которого хотите редактировать, и откройте новую ссылку.</p></div>`;
    return;
  }
  $('chatSelect').innerHTML = chats.map(c => `<option value="${esc(c.id)}">${c.type === 'private' ? '👤' : '👥'} ${esc(c.title)} · ${c.scripts}</option>`).join('');
  const params = new URLSearchParams(location.hash.slice(1));
  const preferred = [params.get('chat'), localStorage.getItem('bp.chat')].find(id => chats.some(c => c.id === id)) || chats[0].id;
  $('chatSelect').value = preferred;
  state.chatId = preferred;
  await loadScripts();
  const scriptId = params.get('script');
  const script = state.scripts.find(s => s.id === scriptId) || state.scripts[0];
  if (script) loadIntoEditor(script); else newScript();
  setView(window.innerWidth <= 760 && !scriptId ? 'list' : 'code');
  bubble('system', 'Тестовый чат: сообщения уходят только вашему скрипту, store здесь отдельный.');
}

// ------------------------------------------------------------------ events

$('fullView').addEventListener('click', () => {
  state.full = !state.full;
  localStorage.setItem('bp.full', state.full ? '1' : '');
  renderList();
});
$('chatSelect').addEventListener('change', e => switchChat(e.target.value).catch(handleError));
$('search').addEventListener('input', renderList);
$('scriptList').addEventListener('click', e => {
  const item = e.target.closest('.script-item');
  if (item) openScript(item.dataset.id).catch(handleError);
});
$('newScript').addEventListener('click', () => newScript());
$('openExamples').addEventListener('click', () => showExamples().catch(handleError));
const catalogUi = { api, esc, modal, toast, state, handleError };
async function openCatalog() {
  await editorReady;
  if (!state.me || $('catalog')) return;
  const choice = await browseCatalog(catalogUi);
  if (!choice) return;
  if (choice.chat !== state.chatId) {
    $('chatSelect').value = choice.chat;
    await switchChat(choice.chat);
    if (choice.chat !== state.chatId) return;
  }
  await newScript({ ...choice.item, catalogId: choice.item.id });
  if (state.current?.catalogId === choice.item.id) {
    toast('Копия открыта в редакторе. Проверьте код и нажмите «Сохранить» для установки.');
  }
}
for (const id of ['openCatalog', 'catalogTop']) {
  $(id).addEventListener('click', () => openCatalog().catch(handleError));
}
function publish(personal) {
  if (state.dirty) return toast('Сначала сохраните изменения в чате');
  publishTemplate(catalogUi, personal).catch(handleError);
}
$('statsTop').addEventListener('click', () => showStats({ api, esc, handleError: e => { if (e instanceof AuthError) handleError(e); } }));
$('saveBtn').addEventListener('click', () => save());
$('runBtn').addEventListener('click', () => runCurrent());
$('scriptName').addEventListener('input', refreshDirty);
$('scriptFeature').addEventListener('input', refreshDirty);
$('engineSwitch').addEventListener('click', e => {
  const b = e.target.closest('button');
  if (!b || b.disabled || state.current?.id) return;
  const engine = b.dataset.engine;
  const wasTemplate = Object.values(TEMPLATES).includes(editor.value);
  state.current.engine = engine;
  setEngineButtons(engine, false);
  editor.setLanguage(engine);
  if (wasTemplate || !editor.value.trim()) editor.value = TEMPLATES[engine];
  scheduleValidation();
});
$('moreBtn').addEventListener('click', e => showMenu(e.currentTarget, [
  [state.current?.enabled ? '⏸ Выключить' : '▶️ Включить', () => toggleEnabled().catch(handleError), !state.current?.id],
  ['🧪 Запустить тест', () => runCurrent()],
  ...(state.me?.aiEnabled ? [['🧠 Изменить с ИИ…', () => aiDialog('edit')], ['🛠 Исправить с ИИ', () => aiFix(state.lastProblem)]] : []),
  ['📄 Дублировать', () => newScript({ ...state.current, title: (state.current.name || 'Скрипт') + ' (копия)', engine: state.current.engine, source: editor.value })],
  ...(state.me.chats.find(c => c.id === state.chatId)?.admin
    ? [['★ Сохранить в личные', () => publish(true)]] : []),
  ...(state.me.botAdmin ? [['📚 Опубликовать в каталоге', () => publish(false)]] : []),
  ['⬇️ Скачать файл', download],
  ['🗑 Удалить', () => deleteCurrent().catch(handleError), !state.current?.id],
]));
$('userMenu').addEventListener('click', e => showMenu(e.currentTarget, [
  [`👤 ${state.me?.name || ''}${state.me?.botAdmin ? ' · админ' : ''}`, () => {}, true],
  ...(state.me?.botAdmin ? [['📊 Статистика бота', () => showStats({ api, esc })]] : []),
  [`⏳ Вход до ${state.me ? new Date(state.me.expiresAt).toLocaleDateString('ru-RU') : ''}`, () => {}, true],
  ['🚪 Выйти', async () => { await api('POST', '/logout').catch(() => {}); showLogin(); }],
]));
document.querySelectorAll('.tab').forEach(t => t.addEventListener('click', () => selectTab(t.dataset.tab)));
$('tab-errors').addEventListener('click', async e => {
  const b = e.target.closest('[data-open]');
  if (b) openScript(b.dataset.open).catch(handleError);
  const fix = e.target.closest('[data-fix-error]');
  if (fix) {
    await openScript(fix.dataset.fixError).catch(handleError);
    if (state.current?.id === fix.dataset.fixError) aiFix('Error in the chat log: ' + fix.dataset.message);
  }
});
document.addEventListener('click', e => {
  if (e.target.closest('[data-ai-fix]')) aiFix(state.lastProblem);
});
$('aiCreate').addEventListener('click', () => aiDialog('new'));
$('mobileNav').addEventListener('click', e => {
  const b = e.target.closest('button');
  if (b) setView(b.dataset.view);
});
$('chatForm').addEventListener('submit', e => {
  e.preventDefault();
  const text = $('chatText').value.trim();
  if (!text) return;
  $('chatText').value = '';
  send({ type: 'message', text }, text);
});
$('sendSchedule').addEventListener('click', () => send({ type: 'schedule', index: 0 }, '⏰ срабатывание расписания'));
$('sendSticker').addEventListener('click', () => send({ type: 'message', sticker: { emoji: '😀', set_name: 'test', file_id: 'TEST_STICKER' } }, '🎨 стикер 😀'));
$('sendDice').addEventListener('click', () => {
  const value = 1 + Math.floor(Math.random() * 6);
  send({ type: 'message', dice: { emoji: '🎯', value } }, `🎯 дартс: ${value}`);
});
$('sendJoin').addEventListener('click', () => send({ type: 'message', new_members: [{ id: 777, first_name: 'Новичок' }] }, '👋 в чат вошёл Новичок'));
$('resetChat').addEventListener('click', () => {
  chatLog.innerHTML = '';
  state.resetPlayground = true;
  $('storeView').classList.add('hidden');
  bubble('system', 'Тестовый чат и его store очищены');
});
window.addEventListener('beforeunload', e => { if (state.dirty) { e.preventDefault(); e.returnValue = ''; } });

// iOS: keep the layout above the on-screen keyboard
if (window.visualViewport) {
  const fit = () => { document.documentElement.style.height = window.visualViewport.height + 'px'; };
  window.visualViewport.addEventListener('resize', fit);
  fit();
}

renderAccessory();
const editorReady = boot();
