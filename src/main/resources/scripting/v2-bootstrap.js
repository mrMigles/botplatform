// Scripting v2 runtime API. Evaluated in every sandbox context before the user script.
// The host object is captured in this closure only: user code can not reach it, it only sees
// the frozen API objects defined below.
(function (host) {
  'use strict';

  for (const name of ['load', 'loadWithNewGlobal', 'print', 'printErr', 'quit', 'exit', 'Graal',
    'Polyglot', 'Java', 'Packages', 'java', 'javax', 'com', 'org', 'net', 'edu', 'readline',
    'readbuffer', 'read', 'console', 'javafx', 'SharedArrayBuffer', 'Atomics']) {
    try { delete globalThis[name]; } catch (e) { /* ignore */ }
  }

  // Binary buffers live outside the string limit: cap every way to allocate one.
  const MAX_BUFFER = 8 * 1024 * 1024;
  const tooBig = () => new RangeError('Слишком большой буфер: максимум 8 МБ');
  const bytes = (n, per) => (typeof n === 'number' ? n : Number(n)) * per;
  for (const name of ['ArrayBuffer', 'Int8Array', 'Uint8Array', 'Uint8ClampedArray', 'Int16Array',
    'Uint16Array', 'Int32Array', 'Uint32Array', 'Float32Array', 'Float64Array', 'BigInt64Array',
    'BigUint64Array']) {
    const Original = globalThis[name];
    if (typeof Original !== 'function') continue;
    const per = Original.BYTES_PER_ELEMENT || 1;
    const guarded = new Proxy(Original, {
      construct(target, args, newTarget) {
        const first = args[0];
        if (first !== null && typeof first === 'object' && !(first instanceof Original)) {
          const length = first.byteLength !== undefined && name !== 'ArrayBuffer'
            ? first.byteLength / per : first.length;
          if (bytes(length || 0, per) > MAX_BUFFER) throw tooBig();
        } else if (first !== null && typeof first !== 'object' && bytes(first || 0, per) > MAX_BUFFER) {
          throw tooBig();
        }
        const o = args[1];
        if (o !== null && typeof o === 'object' && o.maxByteLength !== undefined
          && Number(o.maxByteLength) > MAX_BUFFER) throw tooBig();
        return Reflect.construct(target, args, newTarget === guarded ? target : newTarget);
      }
    });
    Object.defineProperty(Original.prototype, 'constructor',
      { value: guarded, writable: false, configurable: false });
    Object.defineProperty(globalThis, name, { value: guarded, writable: false, configurable: false });
  }
  for (const method of ['resize', 'transfer', 'transferToFixedLength']) {
    const original = ArrayBuffer.prototype[method];
    if (typeof original !== 'function') continue;
    Object.defineProperty(ArrayBuffer.prototype, method, {
      value: function (n) {
        if (n !== undefined && Number(n) > MAX_BUFFER) throw tooBig();
        return original.apply(this, arguments);
      }, writable: false, configurable: false
    });
  }

  const handlers = [];
  const schedules = [];
  const config = { order: 100, stop: true };

  const str = v => (v === undefined || v === null) ? '' : String(v);

  function options(o) {
    if (o === undefined || o === null) return '{}';
    if (typeof o !== 'object') throw new TypeError('Опции должны быть объектом, например {html: true}');
    return JSON.stringify(o);
  }

  function handlerOptions(o) {
    return Object.assign({ stop: true }, o || {});
  }

  function user(u) {
    if (!u) return null;
    const name = [u.first_name, u.last_name].filter(Boolean).join(' ') || u.username || String(u.id);
    return Object.freeze({
      id: u.id, username: u.username || null, firstName: u.first_name || '',
      lastName: u.last_name || '', name, isBot: !!u.is_bot,
      mention: u.username ? '@' + u.username : name
    });
  }

  // ---- files: the bytes stay in the host, scripts hold frozen objects mapped to handles
  const held = new WeakMap();
  const EXT_BY_MIME = {
    'audio/wav': 'wav', 'audio/x-wav': 'wav', 'audio/wave': 'wav', 'audio/vnd.wave': 'wav',
    'audio/ogg': 'ogg', 'audio/opus': 'opus', 'audio/mpeg': 'mp3', 'audio/mp3': 'mp3',
    'audio/mp4': 'm4a', 'audio/x-m4a': 'm4a', 'audio/aac': 'aac', 'audio/flac': 'flac',
    'audio/x-flac': 'flac', 'video/mp4': 'mp4', 'video/webm': 'webm', 'video/quicktime': 'mov',
    'image/jpeg': 'jpg', 'image/png': 'png', 'image/gif': 'gif', 'image/webp': 'webp',
    'application/pdf': 'pdf', 'text/plain': 'txt', 'application/json': 'json', 'text/csv': 'csv'
  };

  function extOf(name, mime) {
    const m = /\.([A-Za-z0-9]{1,8})$/.exec(name || '');
    if (m) return m[1].toLowerCase();
    return EXT_BY_MIME[String(mime || '').toLowerCase()] || '';
  }

  function fileData(json) {
    const info = JSON.parse(json);
    const handle = info.handle;
    const f = {
      name: info.name, mimeType: info.mimeType, size: info.size, ext: extOf(info.name, info.mimeType),
      text: () => host.fileText(handle),
      base64: () => host.fileBase64(handle),
      convert: target => fileData(host.mediaConvert(handle, str(target))),
      toVoice: () => fileData(host.mediaConvert(handle, 'voice')),
      toMp3: () => fileData(host.mediaConvert(handle, 'mp3'))
    };
    Object.freeze(f);
    held.set(f, handle);
    return f;
  }

  // what a script may pass as a file: downloaded/converted file, an attachment or a file id
  function toFile(src) {
    if (src !== null && typeof src === 'object') {
      if (held.has(src)) return src;
      if (src.fileId) return files.download(src);
    }
    if (typeof src === 'string' && src) return files.download(src);
    throw new TypeError('Нужен файл: m.file, результат files.download / media.toVoice или file id');
  }

  const DEFAULT_NAME = { voice: 'voice.ogg', photo: 'photo.jpg', video_note: 'video.mp4', video: 'video.mp4',
    animation: 'animation.mp4', audio: 'audio', document: 'file' };

  function attachment(kind, raw) {
    if (!raw || !raw.file_id) return null;
    const mimeType = raw.mime_type || (kind === 'photo' ? 'image/jpeg' : kind === 'voice' ? 'audio/ogg'
      : kind === 'video_note' ? 'video/mp4' : null);
    let name = raw.file_name || DEFAULT_NAME[kind] || 'file';
    if (!/\.[A-Za-z0-9]{1,8}$/.test(name) && EXT_BY_MIME[mimeType]) name += '.' + EXT_BY_MIME[mimeType];
    const a = {
      kind: kind === 'video_note' ? 'videoNote' : kind,
      fileId: raw.file_id, uniqueId: raw.file_unique_id || null, name, mimeType,
      ext: extOf(name, mimeType), size: raw.file_size || null,
      duration: raw.duration === undefined ? null : raw.duration,
      width: raw.width || null, height: raw.height || null,
      title: raw.title || null, performer: raw.performer || null
    };
    a.download = () => files.download(a);
    a.toVoice = () => files.download(a).toVoice();
    a.toMp3 = () => files.download(a).toMp3();
    return Object.freeze(a);
  }

  function attachments(raw) {
    const photo = raw.photo && raw.photo.length ? raw.photo[raw.photo.length - 1] : null;
    return {
      animation: attachment('animation', raw.animation),
      document: raw.animation ? null : attachment('document', raw.document),
      audio: attachment('audio', raw.audio),
      voice: attachment('voice', raw.voice),
      video: attachment('video', raw.video),
      videoNote: attachment('video_note', raw.video_note),
      photoFile: attachment('photo', photo)
    };
  }

  function mediaSend(kind, id, src, caption, o) {
    if (src !== null && typeof src === 'object') {
      if (held.has(src)) return host.sendFile(kind, id, held.get(src), str(caption), options(o));
      if (src.fileId) return host.sendMedia(kind, id, String(src.fileId), str(caption), options(o));
      throw new TypeError('Нужен URL, file id, m.file или файл из files.download / media.toVoice');
    }
    return host.sendMedia(kind, id, str(src), str(caption), options(o));
  }

  const files = Object.freeze({
    download(src, name) {
      if (src !== null && typeof src === 'object' && held.has(src)) return src;
      const a = (src !== null && typeof src === 'object') ? src : { fileId: str(src) };
      return fileData(host.fileDownload(str(a.fileId), str(name || a.name), str(a.mimeType)));
    },
    fromText: (text, name, mimeType) => fileData(host.fileFromText(str(text), str(name || 'file.txt'), str(mimeType)))
  });

  const media = Object.freeze({
    convert: (src, target) => toFile(src).convert(target),
    toVoice: src => toFile(src).toVoice(),
    toMp3: src => toFile(src).toMp3()
  });

  function chatApi(id) {
    id = String(id);
    return Object.freeze({
      id,
      ...(id === String(host.chatId()) ? { typing: () => host.typing() } : {}),
      send: (text, o) => host.send(id, str(text), options(o)),
      sendPhoto: (src, caption, o) => mediaSend('photo', id, src, caption, o),
      sendVideo: (src, caption, o) => mediaSend('video', id, src, caption, o),
      sendAnimation: (src, caption, o) => mediaSend('animation', id, src, caption, o),
      sendDocument: (src, caption, o) => mediaSend('document', id, src, caption, o),
      sendAudio: (src, caption, o) => mediaSend('audio', id, src, caption, o),
      sendVoice: (src, caption, o) => mediaSend('voice', id, src, caption, o),
      sendSticker: (fileId, o) => host.sendSticker(id, str(fileId), options(o)),
      sendRandomSticker: (set, emoji, o) => host.sendRandomSticker(id, str(set), str(emoji), options(o)),
      sendDice: (emoji, o) => host.sendDice(id, str(emoji || '🎲'), options(o)),
      edit: (messageId, text, o) => host.editMessage(id, Number(messageId), str(text), options(o)),
      delete: messageId => host.deleteMessage(id, Number(messageId)),
      forward: (messageId, toChatId) => host.forward(toChatId === undefined ? id : String(toChatId), id, Number(messageId)),
      pin: messageId => host.pin(id, Number(messageId)),
      setTitle: title => host.setTitle(id, str(title))
    });
  }

  function message(raw) {
    if (!raw) return null;
    const chatId = String(raw.chat ? raw.chat.id : host.chatId());
    const target = chatApi(chatId);
    const photo = raw.photo && raw.photo.length ? raw.photo[raw.photo.length - 1].file_id : null;
    const found = attachments(raw);
    const replyOpts = o => Object.assign({}, o || {}, { replyTo: raw.message_id });
    const m = {
      id: raw.message_id,
      text: raw.text || '',
      date: raw.date,
      chat: Object.freeze({
        id: chatId,
        title: raw.chat ? (raw.chat.title || [raw.chat.first_name, raw.chat.last_name].filter(Boolean).join(' ')) : '',
        type: raw.chat ? raw.chat.type : null
      }),
      from: user(raw.from),
      sticker: raw.sticker ? Object.freeze({ fileId: raw.sticker.file_id, emoji: raw.sticker.emoji || '', set: raw.sticker.set_name || '' }) : null,
      dice: raw.dice ? Object.freeze({ emoji: raw.dice.emoji, value: raw.dice.value }) : null,
      photo,
      document: found.document, audio: found.audio, voice: found.voice, video: found.video,
      videoNote: found.videoNote, animation: found.animation,
      file: found.animation || found.document || found.audio || found.voice || found.video
        || found.videoNote || found.photoFile || null,
      caption: raw.caption || '',
      isForward: !!(raw.forward_from || raw.forward_sender_name || raw.forward_from_chat || raw.forward_origin),
      members: (raw.new_chat_members || []).map(user),
      left: user(raw.left_chat_member),
      raw,
      reply: (text, o) => target.send(text, Object.assign({}, o || {}, { replyTo: raw.message_id })),
      replyPhoto: (url, caption, o) => target.sendPhoto(url, caption, Object.assign({}, o || {}, { replyTo: raw.message_id })),
      replySticker: (fileId, o) => target.sendSticker(fileId, Object.assign({}, o || {}, { replyTo: raw.message_id })),
      replyVoice: (src, caption, o) => target.sendVoice(src, caption, replyOpts(o)),
      replyAudio: (src, caption, o) => target.sendAudio(src, caption, replyOpts(o)),
      replyDocument: (src, caption, o) => target.sendDocument(src, caption, replyOpts(o)),
      replyVideo: (src, caption, o) => target.sendVideo(src, caption, replyOpts(o)),
      edit: (text, o) => target.edit(raw.message_id, text, o),
      delete: () => target.delete(raw.message_id),
      forward: toChatId => target.forward(raw.message_id, toChatId),
      pin: () => target.pin(raw.message_id)
    };
    m.replyTo = raw.reply_to_message ? message(raw.reply_to_message) : null;
    return m;
  }

  function callback(raw) {
    return Object.freeze({
      id: raw.id,
      data: raw.data || '',
      payload: raw.data || '',
      from: user(raw.from),
      message: message(raw.message),
      answer: (text, o) => host.answerCallback(str(text), !!(o && o.alert))
    });
  }

  function register(kind, detail, match, fn, o) {
    if (typeof fn !== 'function') throw new TypeError(kind + ': обработчик должен быть функцией');
    host.register(kind, str(detail));
    handlers.push({ match, fn, opts: handlerOptions(o) });
  }

  // JS \b only knows Latin letters, so /\bкот\b/ never matches Russian text. Inside on.text
  // patterns \b is rewritten to a Unicode-aware boundary; the original is kept when the
  // rewritten pattern is invalid (identity escapes are stricter with the u flag).
  const WORD = '[\\p{L}\\p{N}_]';
  const BOUNDARY = '(?:(?<=' + WORD + ')(?!' + WORD + ')|(?<!' + WORD + ')(?=' + WORD + '))';

  function unicodeBoundaries(re) {
    const src = re.source;
    if (src.indexOf('\\b') < 0 || re.flags.indexOf('u') >= 0 || re.flags.indexOf('v') >= 0) return re;
    let out = '', inClass = false, changed = false;
    for (let i = 0; i < src.length; i++) {
      const c = src[i];
      if (c === '\\') {
        const next = src[i + 1];
        if (next === 'b' && !inClass) { out += BOUNDARY; changed = true; } else { out += c + (next === undefined ? '' : next); }
        i++;
        continue;
      }
      if (c === '[') inClass = true;
      else if (c === ']') inClass = false;
      out += c;
    }
    if (!changed) return re;
    try { return new RegExp(out, re.flags + 'u'); } catch (e) { return re; }
  }

  function textMatcher(pattern) {
    if (pattern instanceof RegExp) {
      const re = unicodeBoundaries(pattern);
      return text => { re.lastIndex = 0; return re.exec(text); };
    }
    if (Array.isArray(pattern)) {
      const variants = pattern.map(p => String(p).trim().toLowerCase());
      return text => variants.includes(text.trim().toLowerCase()) ? [text] : null;
    }
    const expected = String(pattern).trim().toLowerCase();
    return text => text.trim().toLowerCase() === expected ? [text] : null;
  }

  // on.file filters: 'wav', ['wav', 'mp3'], '.mp3', 'audio/*', 'audio/x-wav', 'voice', 'document'
  function fileFilter(filter) {
    if (filter === null || filter === undefined) return () => true;
    if (typeof filter === 'function') throw new TypeError('on.file: фильтр — расширение, MIME-тип или тип файла, например on.file(\'wav\', m => ...)');
    const list = (Array.isArray(filter) ? filter : [filter]).map(f => String(f).trim().toLowerCase().replace(/^\./, ''));
    return f => list.some(item => {
      if (item.includes('/')) {
        const mime = String(f.mimeType || '').toLowerCase();
        return item.endsWith('/*') ? mime.startsWith(item.slice(0, -1)) : mime === item;
      }
      return item === f.ext || item === f.kind.toLowerCase() || (item === 'video_note' && f.kind === 'videoNote');
    });
  }

  function parseCommand(text, bot) {
    if (!text || text[0] !== '/') return null;
    const match = /^\/([A-Za-z0-9_]+)(?:@([A-Za-z0-9_]+))?(?:\s+([\s\S]*))?$/.exec(text.trim());
    if (!match) return null;
    if (match[2] && bot && match[2].toLowerCase() !== bot.toLowerCase()) return null;
    return { name: match[1].toLowerCase(), args: (match[3] || '').trim() };
  }

  const on = Object.freeze({
    message(filterOrHandler, handlerOrOptions, maybeOptions) {
      let filter = null, fn = filterOrHandler, o = handlerOrOptions;
      if (typeof handlerOrOptions === 'function') { filter = filterOrHandler; fn = handlerOrOptions; o = maybeOptions; }
      register('message', filter ? 'filter' : '', ev => {
        if (ev.kind !== 'message') return null;
        const m = message(ev.message);
        if (filter) {
          host.setPhase('filter');
          const ok = filter(m);
          host.setPhase('register');
          if (!ok) return null;
        }
        return m;
      }, fn, o);
    },
    text(pattern, fn, o) {
      if (pattern === undefined || pattern === null) throw new TypeError('on.text: нужен текст или /регулярка/');
      const matcher = textMatcher(pattern);
      register('text', String(pattern), ev => {
        if (ev.kind !== 'message' || !ev.message.text) return null;
        const found = matcher(ev.message.text);
        if (!found) return null;
        const m = message(ev.message);
        m.match = found;
        return m;
      }, fn, o);
    },
    command(names, fn, o) {
      const list = (Array.isArray(names) ? names : [names]).map(n => String(n).replace(/^\//, '').toLowerCase());
      if (!list.length || list.some(n => !/^[a-z0-9_]{1,32}$/.test(n))) throw new TypeError('on.command: имя команды из латиницы, цифр и _');
      register('command', list.join(','), ev => {
        if (ev.kind !== 'message') return null;
        const cmd = parseCommand(ev.message.text, ev.bot);
        if (!cmd || !list.includes(cmd.name)) return null;
        const m = message(ev.message);
        m.command = cmd.name;
        m.args = cmd.args;
        return m;
      }, fn, o);
    },
    sticker(filterOrHandler, handlerOrOptions, maybeOptions) {
      let filter = null, fn = filterOrHandler, o = handlerOrOptions;
      if (typeof handlerOrOptions === 'function') { filter = String(filterOrHandler); fn = handlerOrOptions; o = maybeOptions; }
      register('sticker', filter || '', ev => {
        if (ev.kind !== 'message' || !ev.message.sticker) return null;
        const s = ev.message.sticker;
        if (filter && filter !== s.emoji && filter !== s.set_name && filter !== s.file_id) return null;
        return message(ev.message);
      }, fn, o);
    },
    dice(filterOrHandler, handlerOrOptions, maybeOptions) {
      let filter = null, fn = filterOrHandler, o = handlerOrOptions;
      if (typeof handlerOrOptions === 'function') { filter = String(filterOrHandler); fn = handlerOrOptions; o = maybeOptions; }
      register('dice', filter || '', ev => {
        if (ev.kind !== 'message' || !ev.message.dice) return null;
        if (filter && filter !== ev.message.dice.emoji) return null;
        return message(ev.message);
      }, fn, o);
    },
    file(filterOrHandler, handlerOrOptions, maybeOptions) {
      let filter = null, fn = filterOrHandler, o = handlerOrOptions;
      if (typeof handlerOrOptions === 'function') { filter = filterOrHandler; fn = handlerOrOptions; o = maybeOptions; }
      const accepts = fileFilter(filter);
      register('file', filter === null ? '' : String(filter), ev => {
        if (ev.kind !== 'message') return null;
        const m = message(ev.message);
        if (!m.file || !accepts(m.file)) return null;
        return m;
      }, fn, o);
    },
    join(fn, o) {
      register('join', '', ev => (ev.kind === 'message' && ev.message.new_chat_members) ? message(ev.message) : null, fn, o);
    },
    leave(fn, o) {
      register('leave', '', ev => (ev.kind === 'message' && ev.message.left_chat_member) ? message(ev.message) : null, fn, o);
    },
    callback(prefix, fn, o) {
      if (typeof prefix === 'function') { o = fn; fn = prefix; prefix = ''; }
      const p = str(prefix);
      register('callback', p, ev => {
        if (ev.kind !== 'callback' || !(ev.callback.data || '').startsWith(p)) return null;
        const q = callback(ev.callback);
        return Object.freeze(Object.assign({}, q, { payload: (ev.callback.data || '').slice(p.length) }));
      }, fn, o);
    }
  });

  function every(spec, fn, o) {
    if (typeof fn !== 'function') throw new TypeError('every: обработчик должен быть функцией');
    host.registerSchedule('every', str(spec), str(o && o.tz));
    schedules.push(fn);
  }

  function cron(expression, fn, o) {
    if (typeof fn !== 'function') throw new TypeError('cron: обработчик должен быть функцией');
    host.registerSchedule('cron', str(expression), str(o && o.tz));
    schedules.push(fn);
  }

  function setup(o) {
    if (!o || typeof o !== 'object') return;
    if (o.order !== undefined) { config.order = Number(o.order) | 0; host.setOrder(config.order); }
    if (o.stop !== undefined) config.stop = !!o.stop;
  }

  function response(r) {
    let text = null;
    const body = () => (text === null ? (text = r.body()) : text);
    return Object.freeze({
      status: r.status(),
      ok: r.status() >= 200 && r.status() < 300,
      get text() { return body(); },
      size: r.size(),
      header: name => r.header(String(name)),
      json() { return JSON.parse(body()); },
      file: name => fileData(r.file(str(name))),
      select: css => host.cssSelect(body(), String(css)),
      selectAll: css => JSON.parse(host.cssSelectAll(body(), String(css))),
      attr: (css, name) => host.cssAttr(body(), String(css), String(name)),
      xpath: expression => host.xpath(body(), String(expression))
    });
  }

  function request(o) {
    if (!o || !o.url) throw new TypeError('http: не указан url');
    const headers = Object.assign({}, o.headers || {});
    const call = { method: String(o.method || 'GET').toUpperCase(), url: String(o.url), headers,
      body: null, file: !!o.file };
    let body = o.body;
    if (body !== undefined && body !== null && typeof body === 'object' && (held.has(body) || body.fileId)) {
      call.bodyFile = held.get(toFile(body));
    } else if (body !== undefined && body !== null && typeof body === 'object') {
      body = JSON.stringify(body);
      if (!Object.keys(headers).some(h => h.toLowerCase() === 'content-type')) headers['Content-Type'] = 'application/json';
      call.body = body;
    } else if (body !== undefined && body !== null) {
      call.body = String(body);
    }
    if (o.form !== undefined && o.form !== null) {
      if (typeof o.form !== 'object') throw new TypeError('http: form должен быть объектом {поле: значение или файл}');
      for (const h of Object.keys(headers)) if (h.toLowerCase() === 'content-type') delete headers[h];
      call.form = [];
      for (const [name, value] of Object.entries(o.form)) {
        if (value === undefined || value === null) continue;
        if (typeof value === 'object' && (held.has(value) || value.fileId)) call.form.push({ name, file: held.get(toFile(value)) });
        else call.form.push({ name, value: typeof value === 'object' ? JSON.stringify(value) : String(value) });
      }
    }
    return response(host.http(JSON.stringify(call)));
  }

  const http = Object.freeze({
    request,
    get: (url, o) => request(Object.assign({}, o || {}, { method: 'GET', url })),
    post: (url, body, o) => request(Object.assign({}, o || {}, { method: 'POST', url, body })),
    put: (url, body, o) => request(Object.assign({}, o || {}, { method: 'PUT', url, body })),
    patch: (url, body, o) => request(Object.assign({}, o || {}, { method: 'PATCH', url, body })),
    delete: (url, o) => request(Object.assign({}, o || {}, { method: 'DELETE', url })),
    download(url, o) {
      const r = request(Object.assign({}, o || {}, { method: (o && o.method) || 'GET', url, file: true }));
      if (!r.ok) throw new Error('http.download: сервер ответил ' + r.status);
      return r.file(o && o.name);
    }
  });

  const store = Object.freeze({
    get: key => host.kvGet(str(key)),
    set(key, value) {
      if (value !== null && value !== undefined && typeof value === 'object') throw new TypeError('store.set: для объектов используйте store.setJson');
      host.kvSet(str(key), value === undefined ? null : value);
    },
    incr: (key, delta) => host.kvIncr(str(key), delta === undefined ? 1 : Number(delta)),
    del: key => host.kvDel(str(key)),
    getJson(key, fallback) {
      const value = host.kvGet(str(key));
      if (value === null || value === undefined) return fallback === undefined ? null : fallback;
      try { return JSON.parse(value); } catch (e) { return fallback === undefined ? null : fallback; }
    },
    setJson: (key, value) => host.kvSet(str(key), JSON.stringify(value)),
    all: () => JSON.parse(host.kvList())
  });

  const secrets = Object.freeze({ get: name => host.secret(str(name)) });

  const time = Object.freeze({
    now: () => Date.now(),
    format: (ts, pattern, tz) => host.formatTime(ts === undefined || ts === null ? Date.now() : Number(ts), str(pattern || 'dd.MM.yyyy HH:mm'), str(tz)),
    hour: tz => Number(host.formatTime(Date.now(), 'H', str(tz))),
    weekday: tz => Number(host.formatTime(Date.now(), 'e', str(tz))),
    today: tz => host.formatTime(Date.now(), 'yyyy-MM-dd', str(tz))
  });

  const html = Object.freeze({
    escape: s => str(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
  });

  function random(min, max) {
    if (max === undefined) { max = min === undefined ? 1 : min; min = 0; }
    min = Math.ceil(Number(min)); max = Math.floor(Number(max));
    return Math.floor(Math.random() * (max - min + 1)) + min;
  }

  function pick(list) {
    if (!list || !list.length) return undefined;
    return list[Math.floor(Math.random() * list.length)];
  }

  function log(...args) {
    host.log(args.map(a => typeof a === 'string' ? a : JSON.stringify(a)).join(' '));
  }

  const bot = Object.freeze({ chat: id => chatApi(id), username: host.botUsername() });

  const api = { on, every, cron, setup, http, store, secrets, time, html, random, pick, log, bot, files, media,
    chat: chatApi(host.chatId()), console: Object.freeze({ log, info: log, warn: log, error: log }) };
  for (const name of Object.keys(api)) {
    Object.defineProperty(globalThis, name, { value: api[name], writable: false, configurable: false, enumerable: false });
  }

  return Object.freeze({
    dispatch(eventJson) {
      const ev = JSON.parse(eventJson);
      for (const h of handlers) {
        const arg = h.match(ev);
        if (arg === null || arg === undefined) continue;
        host.setPhase('handle');
        h.fn(arg);
        return (h.opts.stop === false || config.stop === false) ? 'continue' : 'stop';
      }
      return 'skipped';
    },
    schedule(index) {
      host.setPhase('handle');
      schedules[index]({ chat: chatApi(host.chatId()) });
    }
  });
})
