// Lightweight code editor: native <textarea> over a highlighted <pre>. Native input keeps mobile
// keyboards, selection, IME and undo working; the <pre> renders tokens and line numbers.
import { JS, GROOVY } from './completions.js';

const JS_KEYWORDS = new Set(('const let var function return if else for of in while do break continue new '
  + 'typeof instanceof try catch finally throw switch case default true false null undefined this class '
  + 'extends yield await async delete void').split(' '));
const JS_API = new Set(['on', 'every', 'cron', 'setup', 'chat', 'bot', 'store', 'secrets', 'http',
  'time', 'html', 'random', 'pick', 'log', 'console']);
const GROOVY_KEYWORDS = new Set('def return true false null new if else'.split(' '));
const GROOVY_API = new Set(['script', 'when', 'then', 'andThen', 'and', 'or', 'otherwise', 'condition',
  'message', 'reply', 'map', 'secret', 'request', 'text', 'number', 'random', 'cron', 'every', 'loop',
  'retry', 'wrap', 'builder', 'var', 'telegram', 'chat', 'any', 'nothing', 'sticker', 'user', 'now', 'ternary']);
const REGEX_BEFORE = new Set(['(', ',', '=', ':', '[', '!', '&', '|', '?', '{', '}', ';', '+', '-', '*', '%', '<', '>', '~', '^']);
const PAIRS = { '(': ')', '[': ']', '{': '}', "'": "'", '"': '"', '`': '`' };
const CLOSERS = new Set([')', ']', '}']);

const escapeHtml = s => s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');

/** Splits source into [className, text] tokens. */
export function tokenize(src, language) {
  const tokens = [];
  const keywords = language === 'groovy' ? GROOVY_KEYWORDS : JS_KEYWORDS;
  const api = language === 'groovy' ? GROOVY_API : JS_API;
  let i = 0;
  let lastSignificant = '';
  const push = (cls, text) => {
    tokens.push([cls, text]);
    if (cls !== 'c' && text.trim()) lastSignificant = cls === 'o' ? text.trim().slice(-1) : (cls === 'k' ? 'kw:' + text : 'id');
  };
  while (i < src.length) {
    const c = src[i];
    const next = src[i + 1];
    if (c === '/' && next === '/') {
      let j = src.indexOf('\n', i); if (j < 0) j = src.length;
      push('c', src.slice(i, j)); i = j; continue;
    }
    if (c === '/' && next === '*') {
      let j = src.indexOf('*/', i + 2); j = j < 0 ? src.length : j + 2;
      push('c', src.slice(i, j)); i = j; continue;
    }
    if (c === '"' || c === "'" || c === '`') {
      const triple = language === 'groovy' && src.startsWith(c.repeat(3), i);
      const quote = triple ? c.repeat(3) : c;
      let j = i + quote.length;
      while (j < src.length) {
        if (src[j] === '\\') { j += 2; continue; }
        if (src.startsWith(quote, j)) { j += quote.length; break; }
        if (src[j] === '\n' && c !== '`' && !triple) break;
        j++;
      }
      push('s', src.slice(i, j)); i = j; continue;
    }
    if (c === '/' && language === 'js' && (lastSignificant === '' || REGEX_BEFORE.has(lastSignificant)
        || lastSignificant === 'kw:return')) {
      let j = i + 1; let inClass = false;
      while (j < src.length && src[j] !== '\n') {
        if (src[j] === '\\') { j += 2; continue; }
        if (src[j] === '[') inClass = true; else if (src[j] === ']') inClass = false;
        else if (src[j] === '/' && !inClass) { j++; break; }
        j++;
      }
      while (j < src.length && /[a-z]/i.test(src[j])) j++;
      push('r', src.slice(i, j)); i = j; continue;
    }
    if (/[0-9]/.test(c) || (c === '.' && /[0-9]/.test(next || ''))) {
      const m = /^(0x[0-9a-f]+|\d*\.?\d+(e[+-]?\d+)?)/i.exec(src.slice(i));
      push('n', m[0]); i += m[0].length; continue;
    }
    if (/[A-Za-z_$Ѐ-ӿ]/.test(c)) {
      const m = /^[A-Za-z_$Ѐ-ӿ][\w$Ѐ-ӿ]*/.exec(src.slice(i));
      const word = m[0];
      const afterDot = tokens.length && tokens[tokens.length - 1][1].endsWith('.');
      let cls = '';
      if (afterDot) cls = 'p';
      else if (keywords.has(word)) cls = 'k';
      else if (api.has(word)) cls = 'a';
      push(cls, word); i += word.length; continue;
    }
    if (/\s/.test(c)) {
      let j = i; while (j < src.length && /\s/.test(src[j])) j++;
      tokens.push(['', src.slice(i, j)]); i = j; continue;
    }
    push('o', c); i++;
  }
  return tokens;
}

export function highlight(src, language, errorLine) {
  const lines = [];
  let current = '';
  for (const [cls, text] of tokenize(src, language)) {
    const parts = text.split('\n');
    parts.forEach((part, index) => {
      if (index > 0) { lines.push(current); current = ''; }
      if (part) current += cls ? `<span class="t-${cls}">${escapeHtml(part)}</span>` : escapeHtml(part);
    });
  }
  lines.push(current);
  return lines.map((html, index) => `<span class="ln${index + 1 === errorLine ? ' err' : ''}">${html || ' '}</span>`).join('');
}

/** Completion items for the text before the caret. */
export function complete(before, language) {
  const dict = language === 'groovy' ? GROOVY : JS;
  const callChain = /\)\.([\w$]*)$/.exec(before);
  const chain = /((?:[A-Za-z_$][\w$]*\.)*)([A-Za-z_$][\w$]*)?$/.exec(before);
  let prefix = '';
  let members = null;
  if (callChain) {
    prefix = callChain[1];
    if (language === 'groovy') {
      members = Object.assign({}, dict.members.action, dict.members.text, dict.members.script, dict.members.request);
    } else if (/http\.(get|post|put|patch|delete|request)\([^()]*\)\.[\w$]*$/.test(before)) {
      members = dict.members.response;
    } else if (/bot\.chat\([^()]*\)\.[\w$]*$/.test(before)) {
      members = dict.members.chat;
    } else {
      return { prefix, items: [] };
    }
  } else if (chain) {
    prefix = chain[2] || '';
    const path = chain[1] ? chain[1].slice(0, -1).split('.') : [];
    if (path.length) members = resolve(path, dict, language);
    else if (!prefix) return { prefix, items: [] };
  }
  const source = members || dict.globals;
  const lower = prefix.toLowerCase();
  const items = Object.entries(source)
    .filter(([name]) => name.toLowerCase().startsWith(lower) && name !== prefix)
    .map(([name, [kind, sig, doc]]) => ({ label: name, insert: name, kind, sig, doc }));
  if (!members) {
    dict.snippets.filter(([name]) => name.toLowerCase().startsWith(lower) && lower.length >= 2)
      .forEach(([name, body, doc]) => items.push({ label: name, insert: body, kind: 's', sig: '', doc, replacePrefix: name.includes('.') }));
  }
  items.sort((a, b) => (a.kind === 's') - (b.kind === 's') || a.label.localeCompare(b.label));
  return { prefix, items: items.slice(0, 40), chained: !!members };
}

function resolve(path, dict, language) {
  if (language === 'groovy') {
    const last = path[path.length - 1];
    if (last === 'text' || last === 'user') return dict.members.text;
    if (last === 'message' || last === 'reply' || last === 'forward') return dict.members.message;
    if (dict.members[last]) return dict.members[last];
    return Object.assign({}, dict.members.text, dict.members.action);
  }
  const typeOfProp = { message: { from: 'user', replyTo: 'message' }, callback: { from: 'user', message: 'message' } };
  let type = dict.members[path[0]] ? path[0] : dict.types[path[0]];
  for (let i = 1; type && i < path.length; i++) {
    type = (typeOfProp[type] || {})[path[i]] || (dict.types[path[i]] && dict.members[dict.types[path[i]]] ? dict.types[path[i]] : null);
  }
  return type ? dict.members[type] : null;
}

export class CodeEditor {
  constructor(root, options) {
    this.options = options;
    this.language = 'js';
    this.errorLine = null;
    this.coarse = window.matchMedia('(pointer: coarse)').matches;
    root.innerHTML = '';
    this.scroll = root;
    this.code = document.createElement('div');
    this.code.className = 'code';
    this.pre = document.createElement('pre');
    this.pre.className = 'code-highlight';
    this.pre.setAttribute('aria-hidden', 'true');
    this.input = document.createElement('textarea');
    this.input.className = 'code-input';
    this.input.spellcheck = false;
    this.input.autocapitalize = 'off';
    this.input.setAttribute('autocomplete', 'off');
    this.input.setAttribute('autocorrect', 'off');
    this.input.setAttribute('aria-label', 'Код скрипта');
    this.mirror = document.createElement('div');
    this.mirror.className = 'code-highlight';
    this.mirror.style.position = 'absolute';
    this.mirror.style.visibility = 'hidden';
    this.mirror.style.inset = '0 auto auto 0';
    this.mirror.style.width = '100%';
    this.popup = document.createElement('div');
    this.popup.className = 'completions hidden';
    this.code.append(this.pre, this.mirror, this.input, this.popup);
    root.append(this.code);
    this.items = [];
    this.active = 0;
    this.bind();
    this.render();
  }

  get value() { return this.input.value; }

  set value(text) {
    this.input.value = text;
    this.closePopup();
    this.render();
  }

  /** Replaces the whole text as one undoable edit (Ctrl+Z restores the previous code). */
  replaceAll(text) {
    this.input.focus();
    this.input.setSelectionRange(0, this.input.value.length);
    this.insert(text);
    this.input.setSelectionRange(0, 0);
    this.scroll.scrollTop = 0;
  }

  setLanguage(language) { this.language = language; this.render(); }

  setErrorLine(line) { this.errorLine = line || null; this.render(); }

  focus() { this.input.focus(); }

  render() {
    this.pre.innerHTML = highlight(this.input.value + '\n', this.language, this.errorLine);
  }

  bind() {
    this.input.addEventListener('input', () => {
      this.render();
      this.options.onChange?.(this.value);
      this.suggest(false);
    });
    this.input.addEventListener('keydown', e => this.keydown(e));
    this.input.addEventListener('blur', () => setTimeout(() => this.closePopup(), 150));
    this.input.addEventListener('click', () => this.closePopup());
    this.popup.addEventListener('mousedown', e => {
      const item = e.target.closest('.completion');
      if (item) { e.preventDefault(); this.accept(Number(item.dataset.index)); }
    });
  }

  /** Inserts text at the selection keeping the native undo stack. */
  insert(text, selectStart, selectEnd) {
    this.input.focus();
    const ok = document.execCommand && document.execCommand('insertText', false, text);
    if (!ok) {
      this.input.setRangeText(text, this.input.selectionStart, this.input.selectionEnd, 'end');
      this.input.dispatchEvent(new Event('input'));
    }
    if (selectStart !== undefined) {
      const end = this.input.selectionStart;
      this.input.setSelectionRange(end - text.length + selectStart, end - text.length + (selectEnd ?? selectStart));
    }
  }

  keydown(e) {
    const input = this.input;
    const { selectionStart: start, selectionEnd: end, value } = input;
    const popupOpen = !this.popup.classList.contains('hidden');
    if (popupOpen) {
      if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
        e.preventDefault();
        this.active = (this.active + (e.key === 'ArrowDown' ? 1 : -1) + this.items.length) % this.items.length;
        this.drawPopup();
        return;
      }
      if (e.key === 'Enter' || e.key === 'Tab') { e.preventDefault(); this.accept(this.active); return; }
      if (e.key === 'Escape') { e.preventDefault(); this.closePopup(); return; }
    }
    const mod = e.ctrlKey || e.metaKey;
    if (mod && e.key.toLowerCase() === 's') { e.preventDefault(); this.options.onSave?.(); return; }
    if (mod && e.key === 'Enter') { e.preventDefault(); this.options.onRun?.(); return; }
    if (mod && e.key === ' ') { e.preventDefault(); this.suggest(true); return; }
    if (mod && e.key === '/') { e.preventDefault(); this.toggleComment(); return; }
    if (e.key === 'Tab') {
      e.preventDefault();
      if (start !== end || e.shiftKey) this.indentLines(e.shiftKey); else this.insert('  ');
      return;
    }
    if (e.key === 'Enter' && !e.shiftKey) {
      e.preventDefault();
      const lineStart = value.lastIndexOf('\n', start - 1) + 1;
      const indent = /^[ \t]*/.exec(value.slice(lineStart, start))[0];
      const before = value[start - 1];
      const after = value[start];
      if ('{[('.includes(before) && before) {
        if (after === PAIRS[before]) {
          this.insert('\n' + indent + '  ' + '\n' + indent, indent.length + 3);
        } else {
          this.insert('\n' + indent + '  ');
        }
      } else {
        this.insert('\n' + indent);
      }
      return;
    }
    if (e.key === 'Backspace' && start === end && start > 0) {
      const before = value[start - 1];
      if (PAIRS[before] && value[start] === PAIRS[before]) {
        e.preventDefault();
        input.setSelectionRange(start - 1, start + 1);
        this.insert('');
        return;
      }
    }
    if (e.key.length === 1 && !mod) {
      const next = value[start];
      if ((CLOSERS.has(e.key) || e.key === '"' || e.key === "'" || e.key === '`') && next === e.key && start === end) {
        e.preventDefault();
        input.setSelectionRange(start + 1, start + 1);
        return;
      }
      if (PAIRS[e.key]) {
        const isQuote = !'([{'.includes(e.key);
        const prev = value[start - 1] || '';
        const canClose = !next || /[\s)\]},;]/.test(next);
        if (start !== end) {
          e.preventDefault();
          const selected = value.slice(start, end);
          this.insert(e.key + selected + PAIRS[e.key], 1, 1 + selected.length);
          return;
        }
        if (canClose && !(isQuote && /[\w$]/.test(prev))) {
          e.preventDefault();
          this.insert(e.key + PAIRS[e.key], 1);
        }
      }
    }
  }

  indentLines(outdent) {
    const input = this.input;
    const { value } = input;
    const lineStart = value.lastIndexOf('\n', input.selectionStart - 1) + 1;
    let lineEnd = value.indexOf('\n', input.selectionEnd - (input.selectionEnd > input.selectionStart ? 1 : 0));
    if (lineEnd < 0) lineEnd = value.length;
    const block = value.slice(lineStart, lineEnd);
    const changed = block.split('\n').map(line => outdent ? line.replace(/^ {1,2}/, '') : '  ' + line).join('\n');
    input.setSelectionRange(lineStart, lineEnd);
    this.insert(changed, 0, changed.length);
  }

  toggleComment() {
    const input = this.input;
    const { value } = input;
    const lineStart = value.lastIndexOf('\n', input.selectionStart - 1) + 1;
    let lineEnd = value.indexOf('\n', input.selectionEnd);
    if (lineEnd < 0) lineEnd = value.length;
    const lines = value.slice(lineStart, lineEnd).split('\n');
    const commented = lines.every(l => /^\s*\/\//.test(l) || !l.trim());
    const changed = lines.map(l => commented ? l.replace(/^(\s*)\/\/ ?/, '$1') : (l.trim() ? l.replace(/^(\s*)/, '$1// ') : l)).join('\n');
    input.setSelectionRange(lineStart, lineEnd);
    this.insert(changed, 0, changed.length);
  }

  /** Recomputes completions; explicit = Ctrl+Space. */
  suggest(explicit) {
    const before = this.input.value.slice(0, this.input.selectionStart);
    if (this.input.selectionStart !== this.input.selectionEnd) return this.closePopup();
    const result = complete(before, this.language);
    const lastChar = before.slice(-1);
    const show = explicit || (result.items.length && (result.chained || result.prefix.length >= 2))
      && (/[\w$.]/.test(lastChar));
    this.prefix = result.prefix;
    this.items = show ? result.items : [];
    this.active = 0;
    this.options.onSuggestions?.(this.items, item => this.acceptItem(item));
    if (!this.items.length || this.coarse) return this.closePopup(true);
    this.drawPopup();
    this.positionPopup();
  }

  drawPopup() {
    this.popup.innerHTML = this.items.map((item, index) => `
      <div class="completion${index === this.active ? ' active' : ''}" data-index="${index}">
        <span class="kind">${{ f: 'ƒ', p: '◆', s: '✦', k: 'k' }[item.kind] || '•'}</span>
        <span><span class="label">${escapeHtml(item.label)}</span> <span class="sig">${escapeHtml(item.sig || '')}</span></span>
        ${index === this.active && item.doc ? `<span class="doc">${escapeHtml(item.doc)}</span>` : ''}
      </div>`).join('');
    this.popup.classList.remove('hidden');
    // scroll only inside the popup: scrollIntoView would also scroll the editor
    const active = this.popup.querySelector('.active');
    if (active) {
      const p = this.popup;
      if (active.offsetTop < p.scrollTop) p.scrollTop = active.offsetTop;
      else if (active.offsetTop + active.offsetHeight > p.scrollTop + p.clientHeight) {
        p.scrollTop = active.offsetTop + active.offsetHeight - p.clientHeight;
      }
    }
  }

  positionPopup() {
    const caret = this.input.selectionStart;
    this.mirror.innerHTML = escapeHtml(this.input.value.slice(0, caret)) + '<span class="caret-mark">​</span>';
    const mark = this.mirror.querySelector('.caret-mark');
    const lineHeight = parseFloat(getComputedStyle(this.input).lineHeight) || 20;
    const maxLeft = Math.max(0, this.code.clientWidth - 260);
    const below = mark.offsetTop + lineHeight + 2;
    const visibleBottom = this.scroll.scrollTop + this.scroll.clientHeight;
    const height = this.popup.offsetHeight;
    const above = mark.offsetTop - height - 2;
    this.popup.style.top = (below + height > visibleBottom && above >= this.scroll.scrollTop ? above : below) + 'px';
    this.popup.style.left = Math.min(mark.offsetLeft, maxLeft) + 'px';
  }

  closePopup(keepSuggestions) {
    this.popup.classList.add('hidden');
    if (!keepSuggestions) {
      this.items = [];
      this.options.onSuggestions?.([], null);
    }
  }

  accept(index) {
    const item = this.items[index];
    if (item) this.acceptItem(item);
  }

  acceptItem(item) {
    const input = this.input;
    const caret = input.selectionStart;
    let removeFrom = caret - (this.prefix || '').length;
    if (item.replacePrefix) {
      const m = /[\w$.]*$/.exec(input.value.slice(0, caret));
      removeFrom = caret - m[0].length;
    }
    input.setSelectionRange(removeFrom, caret);
    let text = item.insert;
    const call = item.kind === 'f' && input.value[caret] !== '(';
    if (call) text += '()';
    this.insert(text, call ? text.length - 1 : text.length);
    this.closePopup();
    if (!call && item.kind === 'p' && this.language === 'js') this.suggest(false);
  }
}
