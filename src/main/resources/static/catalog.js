// Templates are snapshots. Only explicit publication and revision requests write to the catalog.
function fields(esc, title, description = '') {
  return `<label>Название<input class="input" name="title" required maxlength="80" value="${esc(title)}"></label>
    <label>Описание<textarea class="input" name="description" maxlength="400" rows="3"
      placeholder="Оставьте пустым для автоматического описания">${esc(description)}</textarea></label>`;
}

export async function publishTemplate({ state, esc, modal, api, toast }, personal) {
  const script = state.current;
  const dialog = modal(personal ? 'Сохранить в личные' : 'Опубликовать в общем каталоге',
    `<form class="catalog-form" id="publication">
      <p>${personal ? 'Копию увидите только вы.' : 'Все пользователи бота увидят код. Проверьте, что в нём нет секретов и личных данных.'}</p>
      ${fields(esc, script.name || script.title)}
      <p>${state.me.aiEnabled ? 'Если описания ещё нет, код отправится ИИ для его создания.' : 'Без описания используем триггеры скрипта.'}</p>
      <button class="btn btn-primary">${personal ? 'Сохранить' : 'Опубликовать'}</button>
    </form>`, { small: true });
  const form = document.getElementById('publication');
  form.onsubmit = async event => {
    event.preventDefault();
    const button = form.querySelector('button');
    button.disabled = true;
    const label = button.textContent;
    button.textContent = 'Сохраняем…';
    try {
      await api('POST', '/catalog', { scriptId: script.id, expectedSource: script.source, personal, ...Object.fromEntries(new FormData(form)) });
      form.closest('.modal')?.querySelector('[data-close]').click();
      toast(personal ? 'Сохранено в личные' : 'Опубликовано в каталоге', 'good');
    } catch (e) {
      toast(e.message, 'bad');
      button.disabled = false;
      button.textContent = label;
    }
  };
  await dialog;
}

export async function browseCatalog({ state, esc, modal, api, toast, handleError }) {
  const dialog = modal('Каталог скриптов', `<div id="catalog">
    <div class="catalog-tools">
      <div class="segmented"><button class="active" data-scope="public">Общий</button>
        <button data-scope="personal">★ Сохранённые</button></div>
      <input class="input" type="search" aria-label="Поиск в каталоге" placeholder="Поиск по названию и описанию">
    </div>
    <section aria-live="polite"></section></div>`);
  const root = document.getElementById('catalog');
  const tools = root.querySelector('.catalog-tools');
  const search = tools.querySelector('input');
  const content = root.querySelector('section');
  let personal = false, generation = 0, timer, choice;
  async function list() {
    tools.hidden = false;
    const ticket = ++generation;
    content.innerHTML = '<p>Загрузка…</p>';
    const items = await api('GET', '/catalog?q=' + encodeURIComponent(search.value));
    if (ticket !== generation) return;
    const shown = items.filter(e => e.personal === personal);
    if (!shown.length) {
      content.innerHTML = `<p>${search.value ? 'Ничего не найдено. Измените запрос.' : personal
        ? 'Чтобы сохранить скрипт, откройте его в чате, где вы администратор, и выберите «⋯ → Сохранить в личные».'
        : 'В общем каталоге пока нет скриптов.'}</p>`;
      return;
    }
    content.innerHTML = `<div class="catalog-grid">${shown.map(e => `
      <button class="catalog-card" data-item="${esc(e.id)}">
        <small>${e.engine === 'js' ? 'JS v2' : 'Groovy v1'}${personal ? '' : ' · Чатов ' + e.chats}</small>
        <strong>${esc(e.title)}</strong><span>${esc(e.description)}</span>
      </button>`).join('')}</div>`;
  }
  const back = '<button class="btn btn-ghost" data-back>← К списку</button>';
  async function detail(id) {
    const ticket = ++generation;
    const item = await api('GET', '/catalog/' + encodeURIComponent(id));
    if (ticket !== generation) return;
    root.closest('.modal-body').scrollTop = 0;
    tools.hidden = true;
    const canEdit = !item.personal && state.me.botAdmin;
    content.innerHTML = `${back}<h3>${esc(item.title)}</h3><p>${esc(item.description)}</p>
      <pre>${esc(item.source)}</pre>
      <p>Откроется копия. Её можно изменить до сохранения в чат.</p>
      <div class="catalog-tools"><select class="input" aria-label="Чат для установки">
      ${state.me.chats.map(c => `<option value="${esc(c.id)}" ${state.chatId === c.id ? 'selected' : ''}>${esc(c.title)}</option>`).join('')}
      </select><button class="btn btn-primary" data-install ${state.chatId ? '' : 'disabled'}>Добавить в чат…</button></div>
      <div class="actions-row">${canEdit ? '<button class="btn" data-edit>Изменить в каталоге</button>' : ''}
      ${canEdit || item.personal ? '<button class="btn btn-danger" data-remove>Удалить из каталога</button>' : ''}</div>`;
    content.querySelector('[data-install]').onclick = () => {
      choice = { item, chat: content.querySelector('select').value };
      root.closest('.modal').querySelector('[data-close]').click();
    };
    const edit = content.querySelector('[data-edit]');
    if (edit) edit.onclick = () => {
      root.closest('.modal-body').scrollTop = 0;
      content.innerHTML = `${back}<form class="catalog-form">${fields(esc, item.title, item.description)}
        <label>Код<textarea class="input" name="source" required rows="14" spellcheck="false">${esc(item.source)}</textarea></label>
        <button class="btn btn-primary">Сохранить в общем каталоге</button></form>`;
      const form = content.querySelector('form');
      form.elements.description.required = true;
      form.onsubmit = async event => {
        event.preventDefault();
        try {
          await api('PUT', '/catalog/' + encodeURIComponent(id), Object.fromEntries(new FormData(form)));
          toast('Шаблон обновлён', 'good');
          await detail(id);
        } catch (e) { handleError(e); }
      };
    };
    const remove = content.querySelector('[data-remove]');
    if (remove) remove.onclick = async () => {
      if (!confirm('Удалить из каталога? Установленные копии останутся в чатах.')) return;
      try {
        await api('DELETE', '/catalog/' + encodeURIComponent(id));
        await list();
      } catch (e) { handleError(e); }
    };
  }
  root.onclick = event => {
    const button = event.target.closest('button');
    if (!button) return;
    if (button.dataset.scope) {
      personal = button.dataset.scope === 'personal';
      tools.querySelectorAll('button').forEach(b => b.classList.toggle('active', b === button));
    }
    clearTimeout(timer);
    if (button.dataset.scope || button.hasAttribute('data-back')) list().catch(handleError);
    if (button.dataset.item) detail(button.dataset.item).catch(handleError);
  };
  search.oninput = () => {
    generation++;
    content.innerHTML = '<p>Поиск…</p>';
    clearTimeout(timer);
    timer = setTimeout(() => list().catch(handleError), 180);
  };
  search.focus();
  list().catch(handleError);
  await dialog;
  clearTimeout(timer);
  return choice;
}
