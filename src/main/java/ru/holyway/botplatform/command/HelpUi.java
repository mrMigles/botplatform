package ru.holyway.botplatform.command;

import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.bots.AbsSender;
import ru.holyway.botplatform.telegram.ui.Keyboard;
import ru.holyway.botplatform.telegram.ui.Telegram;

import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * /help as a small guide: one message with sections switched by buttons (edited in place).
 * Informational: chat scripts still see the command.
 */
public class HelpUi implements ChatCommand, CallbackHandler {

  private final Supplier<String> commandList;
  private final String botUsername;

  public HelpUi(Supplier<String> commandList, String botUsername) {
    this.commandList = commandList;
    this.botUsername = botUsername == null || botUsername.isBlank() ? "бот" : botUsername;
  }

  @Override
  public List<String> names() {
    return List.of("help", "start");
  }

  @Override
  public String description() {
    return "как пользоваться ботом: ИИ, редактор, скрипты";
  }

  @Override
  public boolean consumes() {
    return false;
  }

  @Override
  public void handle(CommandContext ctx) {
    ctx.send(section("main"), keyboard("main", ctx.chatId()).build());
  }

  @Override
  public Set<String> prefixes() {
    return Set.of("h");
  }

  @Override
  public void handle(CallbackQuery query, Message message, String[] parts, AbsSender sender) {
    String name = parts.length > 2 ? parts[2] : "main";
    Telegram.edit(sender, String.valueOf(message.getChatId()), message.getMessageId(),
        section(name), keyboard(name, String.valueOf(message.getChatId())).build());
  }

  Keyboard keyboard(String section, String chatId) {
    Keyboard keyboard = Keyboard.create();
    if (!"main".equals(section)) {
      if ("web".equals(section) && ScriptViews.webEnabled()) {
        keyboard.editor("🛠 Открыть редактор", chatId, null).row();
      }
      return keyboard.button("« Назад", "bp:h:main").button("✖ Закрыть", "bp:x");
    }
    keyboard.button("🧠 ИИ-разработчик", "bp:h:ai").button("🛠 Веб-редактор", "bp:h:web").row()
        .button("📘 JS за 2 минуты", "bp:h:js").button("📗 Примеры", "bp:h:ex").row()
        .button("📜 Скрипты чата", "bp:l:0").button("📋 Все команды", "bp:h:cmd").row();
    if (ScriptViews.webEnabled()) {
      keyboard.editor("🛠 Открыть редактор", chatId, null).row();
    }
    return keyboard.button("📙 Старый синтаксис v1", "bp:h:v1").button("✖ Закрыть", "bp:x");
  }

  String section(String name) {
    return switch (name) {
      case "ai" -> """
          🧠 <b>ИИ-разработчик</b>

          Опишите словами, что должен делать бот:
          <code>/ai отвечай «и тебе привет» на привет и шли стикер с котиком</code>
          <code>/ai каждое утро в 9 по Москве присылай курс доллара</code>
          <code>/ai /quiz — викторина с кнопками и таблицей лидеров</code>

          Что происходит:
          1️⃣ ИИ пишет скрипт
          2️⃣ сам гоняет тесты на тестовом чате и исправляет ошибки
          3️⃣ ставит фичу в чат и присылает карточку: что делает и как пользоваться

          • <b>Доработать</b> — ответьте на карточку фичи: <code>/ai добавь кнопку «ещё»</code>
          • <b>С контекстом</b> — ответьте <code>/ai …</code> на стикер, фото или сообщение человека: ИИ возьмёт id стикера и пака, автора, текст. <code>/ai шли этот стикер, когда пишут «ору»</code>
          • <b>Удалить</b> — кнопка 🗑 на карточке результата (для доработки — ↩️ вернуть как было)
          • <b>Посмотреть код</b> — кнопка 📄 или /list
          Лимиты: 10 запросов в час на человека, 150 в сутки на чат.""";
      case "web" -> """
          🛠 <b>Веб-редактор</b>

          Полноценный редактор скриптов в браузере, работает и с телефона:
          • подсветка кода и автодополнение по всем командам бота
          • проверка ошибок на лету
          • 🧪 тест-чат — пишете сообщения и видите ответы бота, ничего не отправляя в настоящий чат
          • 📚 каталог с поиском и личными сохранениями
          • 🧠 генерация фич и 🛠 исправление ошибок с ИИ
          • все скрипты чата: включить, выключить, переименовать, удалить

          <b>Как открыть:</b> кнопка «🛠 Редактор» под /list, под карточкой скрипта или ниже — редактор откроется сразу на нужном чате и скрипте, вход через Telegram, без паролей и ссылок. Вход живёт 30 дней, видны все чаты, где вы состоите. Выйти везде — /web_logout.""";
      case "js" -> """
          📘 <b>JavaScript за 2 минуты</b>

          <b>1. Первый скрипт.</b> Отправьте в чат:
          <code>/js on.text('привет', m =&gt; m.reply('И тебе привет!'))</code>
          Напишите «привет» — бот ответит. Готово!

          <b>2. Как устроено.</b> Скрипт говорит боту: «<i>когда</i> случится X, <i>сделай</i> Y»:
          <code>on.command('usd', m =&gt; { … })</code> — команда /usd
          <code>on.text(/кот/i, m =&gt; { … })</code> — слово в сообщении
          <code>on.callback('vote:', q =&gt; { … })</code> — нажатие кнопки
          <code>cron('0 9 * * *', () =&gt; { … }, {tz: 'Europe/Moscow'})</code> — по расписанию

          <b>3. Что можно делать</b> внутри { … }:
          <code>m.reply('текст')</code> · <code>chat.send('текст', {buttons: [[{text: '👍', data: 'vote:yes'}]]})</code>
          <code>m.delete()</code> · <code>chat.sendRandomSticker('НаборСтикеров')</code>
          <code>store.incr('счёт')</code> — запомнить число · <code>http.get(url).json()</code> — сходить в API

          <b>4. Управление.</b> Изменить — ответьте на карточку скрипта новым <code>/js …</code>, удалить — ответьте «-». Все скрипты — /list. Какой скрипт прислал сообщение бота — ответьте на него /who.

          Полная справка: /js_help · примеры: /js_examples
          Удобнее всего писать в веб-редакторе: там подсказки и тест-чат.""";
      case "ex" -> """
          📗 <b>Готовые примеры</b>

          • Наберите <code>@%s</code> и слова для поиска. Отправка результата установит скрипт в чат с ботом. ★ — ваши сохранённые.
          • В веб-редакторе (/web) — 📚 Каталог: проверьте код, выберите чат и измените копию перед установкой.
          • Готовые фичи от ИИ — /ai с описанием.
          • Примеры кода: /js_examples""".formatted(botUsername);
      case "v1" -> """
          📙 <b>Старый синтаксис v1 (Groovy DSL)</b>

          Старые скрипты вида <code>script().when(...).then(...)</code> продолжают работать.
          Новые лучше писать на JS (/js) — он понятнее и мощнее.
          Справка по v1: /script, примеры: /script_examples.""";
      case "cmd" -> "📋 " + commandList.get();
      default -> """
          🤖 <b>Бот со скриптами</b>
          Любую фичу можно добавить в чат прямо сейчас — без программиста и без деплоя.

          <b>Три способа:</b>
          🧠 <b>Попросить ИИ</b> — <code>/ai отвечай на «привет» стикером</code>
          🛠 <b>Веб-редактор</b> — /web: подсветка, подсказки, тест-чат, примеры
          ✍️ <b>Написать самому</b> — <code>/js on.text('привет', m =&gt; m.reply('Хай!'))</code>

          📜 /list — скрипты чата · 🔎 /who — чей это ответ (реплаем) · ⚠️ /logs — ошибки · 🔐 /put — секреты

          📤 /share — в ответ на карточку или отчёт ИИ · 🗑 /trash — корзина за 30 дней

          Выберите раздел 👇""";
    };
  }
}
