// Bot-wide statistics for bot admins: aggregates only, no scripts and no people.

const fmt = n => Number(n || 0).toLocaleString('ru-RU');
const money = n => '$' + Number(n || 0).toFixed(n >= 10 ? 2 : 4);
const dur = s => {
  s = Math.round(s || 0);
  if (s < 60) return s + ' с';
  if (s < 3600) return Math.floor(s / 60) + ' мин ' + (s % 60) + ' с';
  if (s < 86400) return Math.floor(s / 3600) + ' ч ' + Math.floor(s % 3600 / 60) + ' мин';
  return Math.floor(s / 86400) + ' д ' + Math.floor(s % 86400 / 3600) + ' ч';
};

function tile(label, value, hint = '', tone = '') {
  return `<div class="stat-tile ${tone}"><div class="stat-label">${label}</div><div class="stat-value">${value}</div>${hint ? `<div class="stat-hint">${hint}</div>` : ''}</div>`;
}

/** Plain SVG bar chart: works under the strict CSP, follows the theme through CSS classes. */
function chart(title, labels, values, cls, esc) {
  const w = 600, h = 120, pad = 18;
  const max = Math.max(1, ...values);
  const bw = (w - 8) / Math.max(1, values.length);
  const bars = values.map((v, i) => {
    const bh = Math.round((h - pad) * v / max);
    return `<rect class="bar ${cls}" x="${(4 + i * bw).toFixed(1)}" y="${h - pad - bh}" width="${Math.max(1, bw - 2).toFixed(1)}" height="${bh}"><title>${esc(labels[i])}: ${fmt(v)}</title></rect>`;
  }).join('');
  const step = Math.ceil(labels.length / 6);
  const ticks = labels.map((l, i) => i % step === 0
    ? `<text class="tick" x="${(4 + i * bw + bw / 2).toFixed(1)}" y="${h - 4}" text-anchor="middle">${esc(l)}</text>` : '').join('');
  const total = values.reduce((a, b) => a + b, 0);
  return `<div class="chart"><div class="chart-head"><span>${title}</span><span class="muted">всего ${fmt(total)} · пик ${fmt(max === 1 && !total ? 0 : max)}</span></div>
    <svg viewBox="0 0 ${w} ${h}" preserveAspectRatio="none" role="img" aria-label="${esc(title)}">${bars}${ticks}</svg></div>`;
}

function render(d, esc) {
  const s = d.system, sc = d.scripts, l = d.load, ai = d.ai, ser = d.series;
  const heapPct = s.heapMaxMb ? Math.round(s.heapUsedMb * 100 / s.heapMaxMb) : 0;
  const rows = d.chats.map(c => `<tr>
      <td>${c.group ? '👥' : '👤'} ${esc(c.label)}</td>
      <td>${fmt(c.scripts)}${c.broken ? ` <span class="bad">(${c.broken}💥)</span>` : ''}</td>
      <td>${fmt(c.messages)}</td><td>${fmt(c.executions)}</td>
      <td class="${c.errors ? 'bad' : ''}">${fmt(c.errors)}</td>
      <td>${c.scriptSeconds.toFixed(1)} с</td><td>${fmt(c.aiRuns)}</td><td>${fmt(c.tokens)}</td>
      <td>${c.costUsd ? money(c.costUsd) : '—'}</td></tr>`).join('');
  return `
    <div class="stats-periods" role="radiogroup">
      ${[['24h', '24 часа'], ['7d', '7 дней'], ['30d', '30 дней']].map(([code, label]) =>
        `<button type="button" class="btn ${d.period === code ? 'btn-primary' : ''}" data-period="${code}">${label}</button>`).join('')}
      <span class="muted">обновлено ${new Date(d.generatedAt).toLocaleTimeString('ru-RU')}</span>
    </div>
    <h3>Нагрузка за ${esc(d.periodLabel)}</h3>
    <div class="stat-grid">
      ${tile('Сообщений', fmt(l.messages), `активных чатов: ${fmt(l.activeChats)}`)}
      ${tile('Запусков скриптов', fmt(l.executions), `среднее ${fmt(l.avgMillis)} мс · макс ${fmt(l.maxMillis)} мс`)}
      ${tile('Ошибок', fmt(l.errors), `${l.errorRate}% запусков`, l.errors ? 'bad' : '')}
      ${tile('Время скриптов', dur(l.scriptSeconds), 'суммарно на выполнение')}
    </div>
    ${chart('Сообщения', ser.labels, ser.messages, 'c1', esc)}
    ${chart('Запуски скриптов', ser.labels, ser.executions, 'c2', esc)}
    ${chart('Ошибки скриптов', ser.labels, ser.errors, 'c3', esc)}
    <h3>ИИ-агент ${ai.model ? `<span class="muted">· ${esc(ai.model)}</span>` : ''}</h3>
    <div class="stat-grid">
      ${tile('Запросов', fmt(ai.requests), `✅ ${fmt(ai.done)} · ❌ ${fmt(ai.failed)} · ⛔ ${fmt(ai.rejected)}${ai.running ? ` · ⏳ ${ai.running}` : ''}`)}
      ${tile('Токенов', fmt(ai.inputTokens + ai.outputTokens), `вход ${fmt(ai.inputTokens)} · выход ${fmt(ai.outputTokens)}`)}
      ${tile('Стоимость', ai.costUsd ? money(ai.costUsd) : '—', ai.costUsd ? 'по данным провайдера' : 'провайдер не сообщает цену')}
      ${tile('Пользователей ИИ', fmt(ai.users), `среднее время ответа ${ai.avgSeconds} с`)}
    </div>
    ${chart('Запросы к ИИ', ser.labels, ser.ai, 'c4', esc)}
    ${chart('Токены', ser.labels, ser.tokens, 'c5', esc)}
    <h3>Скрипты</h3>
    <div class="stat-grid">
      ${tile('Всего', fmt(sc.total), `в ${fmt(sc.chats)} чатах · известно чатов: ${fmt(d.knownChats)}`)}
      ${tile('JS v2 / Groovy v1', `${fmt(sc.js)} / ${fmt(sc.groovy)}`, `от ИИ: ${fmt(sc.fromAi)}`)}
      ${tile('По расписанию', fmt(sc.scheduled), `выключено: ${fmt(sc.disabled)}`)}
      ${tile('Сломано', fmt(sc.broken), `на проверке: ${fmt(sc.review)}`, sc.broken ? 'bad' : '')}
    </div>
    <h3>Система</h3>
    <div class="stat-grid">
      ${tile('Аптайм', dur(s.uptimeSeconds), `роль: ${esc(s.role)} · Java ${esc(s.java)}`)}
      ${tile('CPU процесса', s.processCpuPercent >= 0 ? s.processCpuPercent + '%' : '—', `всего CPU: ${dur(s.processCpuSeconds)} · ядер ${s.cores}`)}
      ${tile('CPU хоста', s.hostCpuPercent >= 0 ? s.hostCpuPercent + '%' : '—', `load avg ${s.systemLoad >= 0 ? s.systemLoad : '—'}`)}
      ${tile('Память', `${fmt(s.heapUsedMb)} МБ`, `${heapPct}% из ${fmt(s.heapMaxMb)} МБ · потоков ${fmt(s.threads)}`, heapPct > 85 ? 'bad' : '')}
    </div>
    <h3>Чаты <span class="muted">· по нагрузке; чаты, где вас нет, обезличены</span></h3>
    <div class="table-scroll"><table class="stats-table">
      <thead><tr><th>Чат</th><th>Скрипты</th><th>Сообщ.</th><th>Запуски</th><th>Ошибки</th><th>Время</th><th>ИИ</th><th>Токены</th><th>$</th></tr></thead>
      <tbody>${rows || '<tr><td colspan="9" class="muted">Нет данных</td></tr>'}</tbody>
    </table></div>`;
}

export async function showStats({ api, esc, handleError }) {
  const overlay = document.createElement('div');
  overlay.className = 'overlay';
  overlay.innerHTML = `<div class="modal stats-modal" role="dialog" aria-modal="true">
    <div class="modal-head"><h2>📊 Статистика бота</h2><button class="btn btn-ghost btn-icon" data-close type="button" aria-label="Закрыть">✕</button></div>
    <div class="modal-body" id="statsBody"><div class="muted">Загружаю…</div></div></div>`;
  const close = () => { overlay.remove(); document.removeEventListener('keydown', onKey); };
  const onKey = e => { if (e.key === 'Escape') close(); };
  const body = overlay.querySelector('#statsBody');
  const load = async period => {
    try {
      body.innerHTML = render(await api('GET', '/admin/stats?period=' + period), esc);
    } catch (e) {
      body.innerHTML = `<p class="bad">${esc(e.message || 'Не удалось загрузить статистику')}</p>`;
      handleError?.(e);
    }
  };
  overlay.addEventListener('click', e => {
    if (e.target === overlay || e.target.closest('[data-close]')) close();
    const p = e.target.closest('[data-period]');
    if (p) load(p.dataset.period);
  });
  document.addEventListener('keydown', onKey);
  document.body.append(overlay);
  await load('24h');
}
