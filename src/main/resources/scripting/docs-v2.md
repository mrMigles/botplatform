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
- `on.file('wav', m => ...)` — присланный файл; фильтр: расширение, массив, MIME (`'audio/*'`) или тип (`'voice'`, `'document'`, `'photo'`)
- `on.callback('vote:', q => ...)` — нажатие инлайн-кнопки, `q.payload` — данные без префикса
- `every('5m', () => ...)` — периодически (минимум 1 минута)
- `cron('0 9 * * 1-5', () => ..., {tz: 'Europe/Moscow'})` — по расписанию
- `setup({order: 10})` — порядок среди скриптов чата (меньше — раньше)

## Сообщение m
- `m.text`, `m.id`, `m.from` (`id`, `name`, `firstName`, `username`, `mention`), `m.chat`, `m.replyTo`, `m.sticker`, `m.dice`, `m.photo`, `m.file`, `m.document`, `m.audio`, `m.voice`, `m.video`, `m.caption`, `m.isForward`, `m.members`, `m.args`, `m.match`, `m.raw`
- `m.reply(текст, opts)`, `m.replyPhoto(url, подпись)`, `m.replyVoice|replyAudio|replyDocument|replyVideo(файл, подпись)`, `m.replySticker(fileId)`, `m.edit(текст)`, `m.delete()`, `m.forward()`, `m.pin()`

## Чат
- `chat.send(текст, opts)` → id сообщения
- `chat.typing()` показывает «печатает…» в текущем чате. Вызови один раз в обработчике
  перед долгим запросом. Бот обновляет статус до первой отправки в этот чат или выхода
  из обработчика. Без ответа статус исчезает сам за несколько секунд. Каждый вызов
  считается действием. В тестовом чате записывается одно действие `typing`.
- `chat.sendPhoto|sendVideo|sendAnimation|sendDocument|sendAudio|sendVoice(файл, подпись, opts)` — файл: URL, file id, `m.file` или результат `files`/`media`
- `chat.sendSticker(fileId)`, `chat.sendRandomSticker('НаборСтикеров', '😀')`, `chat.sendDice('🎯')`
- `chat.edit(id, текст)`, `chat.delete(id)`, `chat.forward(id)`, `chat.pin(id)`, `chat.setTitle(текст)`
- `bot.chat(id)` — другой чат (автор скрипта должен в нём состоять)
- opts: `{html: true}`, `{buttons: [[{text: '👍', data: 'vote:yes'}, {text: 'Сайт', url: 'https://…'}]]}`, `{replyTo: id}`, `{silent: true}`, `{preview: false}`

## Кнопки q
- `q.data`, `q.payload`, `q.from`, `q.message` (можно `q.message.edit(...)`), `q.answer('текст', {alert: true})`

## Данные
- `store.get(k)`, `store.set(k, v)`, `store.incr(k)` (атомарно), `store.del(k)`, `store.getJson(k, {})`, `store.setJson(k, obj)`, `store.all()`
- `secrets.get('NAME')` — секрет из `/put "NAME" "значение"` (чата или личный автора)

## Файлы и аудио
- `m.file` — вложение: `kind`, `name`, `ext`, `mimeType`, `size`, `duration`, `fileId`
- `m.file.toVoice()` — сконвертировать в голосовое (OGG/Opus), `m.file.toMp3()` — в MP3
- `files.download(m.file)` → файл с `name`, `size`, `text()`, `base64()`, `toVoice()`, `toMp3()`
- `files.fromText('a;b', 'table.csv')` — создать файл для `sendDocument`
- `media.toVoice(файл)`, `media.toMp3(файл)` — то же для любого файла или file id
- Пример: `on.file('wav', m => m.replyVoice(m.file.toVoice()))`

## HTTP
- `http.get(url, {headers})`, `http.post(url, тело, {headers})` — объект уходит как JSON
- ответ: `r.ok`, `r.status`, `r.text`, `r.json()`, `r.select('css')`, `r.selectAll('css')`, `r.attr('css', 'атрибут')`, `r.xpath('//…')`
- файл из ответа: `http.get(url, {file: true}).file()` (до 20 МБ; имя из Content-Disposition или URL) или сразу `http.download(url, {headers})` — ошибка, если ответ не 2xx
- отправить файл: `http.post(url, файл)` — бинарное тело, или `http.post(url, null, {form: {model: 'x', file: m.file}})` — multipart/form-data
- Пример: `on.command('say', m => m.replyVoice(http.download('https://…/tts?text=' + encodeURIComponent(m.args)).toVoice()))`

## Утилиты
- `random(1, 6)`, `pick(['a', 'b'])`, `time.now()`, `time.format(ms, 'HH:mm', 'Europe/Moscow')`, `time.hour(tz)`, `time.weekday(tz)`, `html.escape(s)`, `log(...)` — видно в тест-чате

## Ограничения песочницы
- Нет доступа к файлам сервера, процессам и Java. Файлы — до 20 МБ каждый, до 10 файлов и 50 МБ за событие; конвертация — первые 2 минуты аудио/видео. Лимиты: время выполнения (60 с), число инструкций, длина строк, 50 действий за событие.
