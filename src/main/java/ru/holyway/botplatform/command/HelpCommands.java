package ru.holyway.botplatform.command;

import java.util.List;
import java.util.function.Supplier;

/** /help, /script (v1 docs), /js (v2 docs) and examples. None of them stop chat scripts. */
public final class HelpCommands {

  private HelpCommands() {
  }

  static ChatCommand info(List<String> names, String description, Supplier<String> text) {
    return new ChatCommand() {
      @Override
      public List<String> names() {
        return names;
      }

      @Override
      public String description() {
        return description;
      }

      @Override
      public boolean consumes() {
        return false;
      }

      @Override
      public void handle(CommandContext ctx) {
        ctx.send(text.get(), null);
      }
    };
  }

  public static ChatCommand help(Supplier<String> commandList) {
    return info(List.of("help", "start"), "что умеет бот", () -> """
        🤖 <b>Бот со скриптами</b>

        Любую фичу можно добавить прямо в чат — без деплоя. Скрипт реагирует на сообщения, \
        кнопки, стикеры или расписание и отвечает, удаляет, ходит в HTTP API, хранит данные.

        🧠 <b>Проще всего</b> — попросить ИИ:
        <code>/ai отвечай стикером с котом на «мяу» и считай, сколько раз мяукали</code>

        ✍️ <b>Самому</b>:
        • <b>JavaScript (v2)</b> — /js — рекомендуемый, понятный синтаксис
        • <b>Groovy DSL (v1)</b> — /script — классический <code>script().when(...).then(...)</code>

        """ + commandList.get());
  }

  public static ChatCommand scriptHelp() {
    return info(List.of("script"), "справка по скриптам v1 (Groovy DSL)", () -> """
        📘 <b>Скрипты v1 (Groovy DSL)</b>

        Пример:
        <code>script().when(message.text.eqic("Привет").or(message.text.eqic("Хай"))).then(message.reply(text("И тебе привет, ").add(message.user)).andThen(message.sendSticker("CAADAgADFQADu1dTA7RfTc0IAoxIAg")))</code>

        • <code>.when(условие)</code> — когда срабатывать; условия объединяются <code>.and()</code> / <code>.or()</code>
        • <code>.then(действие)</code> — что делать; цепочка через <code>.andThen()</code>
        • <code>.order(N)</code> — порядок (меньше — раньше), <code>.stopable(false)</code> — не останавливать остальные скрипты

        <b>Условия</b>
        • <code>any()</code> — всегда
        • <code>message.text.[eq|eqic|contains|cic|startWith|matches](строка)</code>
        • <code>reply.text...</code>, <code>message.user...</code>, <code>reply.user...</code>
        • <code>message.isReply()</code>, <code>message.isForward()</code>, <code>message.hasSticker()</code>, <code>message.hasCallback()</code>
        • <code>cron("0 9 * * *")</code>, <code>cron("0 9 * * *", "Europe/Moscow")</code>, <code>every("5m")</code> — по расписанию

        <b>Действия</b>
        • <code>message.send|reply(текст[, ParseMode.HTML])</code>, <code>.sendSticker(id)</code>, <code>.sendStickerFromSet(set)</code>, <code>.sendPhoto(url)</code>, <code>.sendVideo(url)</code>, <code>.delete()</code>, <code>.edit(builder(...))</code>
        • <code>telegram.send(chatId, текст)</code> — в другой чат (вы должны быть его участником)
        • <code>condition(усл).then(...).otherwise(...)</code>, <code>loop(действие, N)</code>, <code>retry(...)</code>, <code>wrap(...)</code>
        • <code>map.put(k, v)</code>, <code>map.get(k)</code>, <code>map.increment(k)</code>, <code>map.remove(k)</code> — хранилище чата
        • <code>var("x").set(...)</code> / <code>var("x")</code> — переменные выполнения

        <b>Значения</b>
        • <code>text("a").add(message.user)</code>, <code>number(...).add|subtract|multiply|divide(...)</code>, <code>random(0, 50)</code>, <code>now()</code>
        • <code>request().get|post(url).header(k, v).param(k, v).body(текст).asJson("$.path")|asString()|asXPath(xpath)</code>
        • <code>secret.get("NAME")</code> — значение из /put

        <b>Команды</b>: /list — управление, /who — какой скрипт прислал сообщение (реплаем), /logs — ошибки, /put — секреты, /clear — удалить все.
        Изменить скрипт — ответить на его карточку новым кодом, удалить — ответить «-».
        «📤 Поделиться» → выберите чат с ботом → отправьте готовое сообщение. Для старых отчётов ИИ ответьте /share.
        Корзина — /trash, восстановление в течение 30 дней.
        Примеры: /script_examples. Новый удобный синтаксис: /js""");
  }

  public static ChatCommand scriptExamples() {
    return info(List.of("script_examples"), null, () -> """
        📗 <b>Примеры v1</b>

        Привет в ответ:
        <code>script().when(message.text.cic("Привет")).then(message.send(text("Привет, ").add(message.user).add("!")))</code>

        Удалить сообщение, на которое ответили «/delete»:
        <code>script().when(message.isReply().and(message.text.eq("/delete"))).then(reply.delete().andThen(message.send("выполнено")))</code>

        Запрос к API:
        <code>script().when(message.text.startWith("/what ")).then(message.send(request().post("http://example.com/api").header("Content-Type","application/json").body(message.text.replace("/what ", "")).asJson("$.response.text")))</code>

        Счётчик:
        <code>script().when(message.text.eqic("+1")).then(map.increment("score").andThen(message.reply(text("Счёт: ").add(map.get("score")))))</code>""");
  }

  public static ChatCommand jsExamples() {
    return info(List.of("js_examples"), "примеры скриптов JavaScript (v2)", () -> """
        📗 <b>Примеры v2 (JavaScript)</b>

        Приветствие:
        <pre><code class="language-javascript">/js on.text(/^(привет|хай)/i, m =&gt; m.reply(`И тебе привет, ${m.from.name}!`))</code></pre>
        Команда с API:
        <pre><code class="language-javascript">/js on.command('usd', m =&gt; {
          const r = http.get('https://open.er-api.com/v6/latest/USD').json()
          m.reply(`1$ = ${r.rates.RUB} ₽`)
        })</code></pre>
        Счётчик и кнопки:
        <pre><code class="language-javascript">/js on.command('like', m =&gt; chat.send('Нравится?', {buttons: [[{text: '👍', data: 'like:yes'}]]}))
        on.callback('like:', q =&gt; {
          const n = store.incr('likes')
          q.answer(`Спасибо! Всего ${n}`)
        })</code></pre>
        По расписанию:
        <pre><code class="language-javascript">/js cron('0 10 * * 1-5', () =&gt; chat.send('Доброе утро ☀️'), {tz: 'Europe/Moscow'})</code></pre>""");
  }

  public static ChatCommand jsHelp() {
    return info(List.of("js_help"), "справка по скриптам JavaScript (v2)", () -> """
        📙 <b>Скрипты v2 (JavaScript)</b>
        Отправьте <code>/js</code> и код. Скрипт регистрирует обработчики:

        <b>Триггеры</b>
        • <code>on.text('привет', m =&gt; ...)</code> — точное совпадение (без учёта регистра); <code>on.text(/regex/i, ...)</code> — регулярка (<code>m.match</code> — группы)
        • <code>on.command('name', m =&gt; ...)</code> — команда /name, аргументы в <code>m.args</code>
        • <code>on.message(m =&gt; ...)</code> или <code>on.message(m =&gt; условие, m =&gt; ...)</code> — любые сообщения
        • <code>on.sticker(m =&gt; ...)</code>, <code>on.dice(m =&gt; ...)</code>, <code>on.callback('prefix', q =&gt; ...)</code>
        • <code>every('5m', () =&gt; ...)</code>, <code>cron('0 9 * * *', () =&gt; ..., {tz: 'Europe/Moscow'})</code>
        В одном скрипте срабатывает первый подходящий обработчик; после него остальные скрипты чата не выполняются (опция <code>{stop: false}</code> — выполнятся).

        <b>Сообщение</b> <code>m</code>: <code>text, id, from{id,username,name}, chat{id,title}, replyTo, sticker{fileId,emoji,set}, dice{emoji,value}, photo, isForward, args, match</code>
        Действия: <code>m.reply(текст, opts)</code>, <code>m.delete()</code>, <code>m.edit(текст, opts)</code>, <code>m.replySticker(fileId)</code>
        <b>Чат</b>: <code>chat.send(текст, opts)</code>, <code>sendPhoto|sendVideo|sendAnimation|sendDocument(url, подпись)</code>, <code>sendSticker(id)</code>, <code>sendRandomSticker(set, emoji?)</code>, <code>sendDice('🎯')</code>, <code>edit(id, текст)</code>, <code>delete(id)</code>, <code>forward(id)</code>, <code>pin(id)</code>, <code>setTitle(t)</code>
        opts: <code>{html: true, buttons: [[{text, data}|{text, url}]], replyTo: id, silent: true}</code>
        <b>Кнопки</b> <code>q</code>: <code>q.data, q.from, q.message, q.answer(текст, {alert: true})</code>

        <b>Данные</b>: <code>store.get/set/incr/del(key)</code>, <code>store.getJson/setJson</code> — хранилище чата; <code>secrets.get('NAME')</code>
        <b>HTTP</b>: <code>http.get(url, {headers})</code>, <code>http.post(url, body, {headers})</code> → <code>{status, ok, text, json(), select(css), xpath(x)}</code>
        <b>Утилиты</b>: <code>random(a, b)</code>, <code>pick(arr)</code>, <code>time.format(ts, 'HH:mm', 'Europe/Moscow')</code>, <code>html.escape(s)</code>, <code>log(...)</code>, <code>bot.chat(id)</code> — другой чат

        Безопасная песочница: нет доступа к файлам, процессам и Java, есть лимиты по времени и памяти.
        Примеры: /js_examples""");
  }
}
