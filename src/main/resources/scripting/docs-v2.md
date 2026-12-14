## Как устроен скрипт
- Скрипт на верхнем уровне только регистрирует обработчики: `on.*`, `every`, `cron`, `setup`. Действия (отправка, `store`, `http`) работают только внутри обработчиков.
- В одном скрипте срабатывает первый подходящий обработчик. После него остальные скрипты чата не выполняются — опция `{stop: false}` это меняет.
- Глобальные переменные сбрасываются на каждом событии. Состояние храните в `store`.
- Всё синхронно: без `async/await`, `setTimeout` и Promise.

## Триггеры
- `on.text('привет', m => ...)` — точное совпадение без учёта регистра; массив вариантов: `on.text(['hi', 'hello'], fn)`
- `on.text(/кот/i, m => ...)` — регулярка, группы в `m.match`
- `on.command('usd', m => ...)` — команда `/usd`, аргументы в `m.args`
- `on.message(m => ...)` или `on.message(m => условие, m => ...)` — любые сообщения
- `on.sticker('😀', m => ...)`, `on.dice('🎯', m => ...)`, `on.join(m => ...)`, `on.leave(m => ...)`
- `on.callback('vote:', q => ...)` — нажатие инлайн-кнопки, `q.payload` — данные без префикса
- `every('5m', () => ...)` — периодически (минимум 1 минута)
- `cron('0 9 * * 1-5', () => ..., {tz: 'Europe/Moscow'})` — по расписанию
- `setup({order: 10})` — порядок среди скриптов чата (меньше — раньше)

## Сообщение m
- `m.text`, `m.id`, `m.from` (`id`, `name`, `firstName`, `username`, `mention`), `m.chat`, `m.replyTo`, `m.sticker`, `m.dice`, `m.photo`, `m.isForward`, `m.members`, `m.args`, `m.match`, `m.raw`
- `m.reply(текст, opts)`, `m.replyPhoto(url, подпись)`, `m.replySticker(fileId)`, `m.edit(текст)`, `m.delete()`, `m.forward()`, `m.pin()`

## Чат
- `chat.send(текст, opts)` → id сообщения
- `chat.sendPhoto|sendVideo|sendAnimation|sendDocument|sendAudio(url, подпись, opts)`
- `chat.sendSticker(fileId)`, `chat.sendRandomSticker('НаборСтикеров', '😀')`, `chat.sendDice('🎯')`
- `chat.edit(id, текст)`, `chat.delete(id)`, `chat.forward(id)`, `chat.pin(id)`, `chat.setTitle(текст)`
- `bot.chat(id)` — другой чат (автор скрипта должен в нём состоять)
- opts: `{html: true}`, `{buttons: [[{text: '👍', data: 'vote:yes'}, {text: 'Сайт', url: 'https://…'}]]}`, `{replyTo: id}`, `{silent: true}`, `{preview: false}`

## Кнопки q
- `q.data`, `q.payload`, `q.from`, `q.message` (можно `q.message.edit(...)`), `q.answer('текст', {alert: true})`

## Данные
- `store.get(k)`, `store.set(k, v)`, `store.incr(k)` (атомарно), `store.del(k)`, `store.getJson(k, {})`, `store.setJson(k, obj)`, `store.all()`
- `secrets.get('NAME')` — секрет из `/put "NAME" "значение"` (чата или личный автора)

## HTTP
- `http.get(url, {headers})`, `http.post(url, тело, {headers})` — объект уходит как JSON
- ответ: `r.ok`, `r.status`, `r.text`, `r.json()`, `r.select('css')`, `r.selectAll('css')`, `r.attr('css', 'атрибут')`, `r.xpath('//…')`

## Утилиты
- `random(1, 6)`, `pick(['a', 'b'])`, `time.now()`, `time.format(ms, 'HH:mm', 'Europe/Moscow')`, `time.hour(tz)`, `time.weekday(tz)`, `html.escape(s)`, `log(...)` — видно в тест-чате

## Ограничения песочницы
- Нет доступа к файлам, процессам и Java. Лимиты: время выполнения, число инструкций, длина строк, 50 действий за событие.
