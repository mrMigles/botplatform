package ru.holyway.botplatform.command;

import ru.holyway.botplatform.runtime.SentMessages;
import ru.holyway.botplatform.storage.SentMessageStore;

import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.bots.AbsSender;
import ru.holyway.botplatform.runtime.ScriptRuntime;
import ru.holyway.botplatform.runtime.ScriptRuntime.LoadedScript;
import ru.holyway.botplatform.scripting.engine.ScriptCompileException;
import ru.holyway.botplatform.scripting.engine.groovy.GroovyDslEngine;
import ru.holyway.botplatform.storage.ErrorLogStore;
import ru.holyway.botplatform.storage.ScriptError;
import ru.holyway.botplatform.storage.ScriptRecord;
import ru.holyway.botplatform.storage.ScriptStore.Deleted;
import ru.holyway.botplatform.telegram.TelegramMessageEntity;
import ru.holyway.botplatform.telegram.ui.Html;
import ru.holyway.botplatform.telegram.ui.Keyboard;
import ru.holyway.botplatform.telegram.ui.Telegram;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.List;
import java.util.Set;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.telegram.telegrambots.meta.api.objects.MessageEntity;
import org.telegram.telegrambots.meta.api.objects.User;

/**
 * Creating, editing and removing scripts from the chat, plus /clear, /logs and /id.
 */
public class ScriptCommands implements CallbackHandler {

  /** A forwarded script waiting for the "install" tap; tokens keep the code out of callbacks. */
  private record PendingInstall(String chatId, String engine, String source) {
  }

  private final ScriptRuntime runtime;
  private final ScriptViews views;
  private final ErrorLogStore errors;
  private final String botUsername;
  private final Cache<String, PendingInstall> pending = Caffeine.newBuilder()
      .expireAfterWrite(Duration.ofHours(24)).maximumSize(10_000).build();
  private final SecureRandom random = new SecureRandom();

  public ScriptCommands(ScriptRuntime runtime, ScriptViews views, ErrorLogStore errors) {
    this(runtime, views, errors, "");
  }

  public ScriptCommands(ScriptRuntime runtime, ScriptViews views, ErrorLogStore errors,
                        String botUsername) {
    this.runtime = runtime;
    this.views = views;
    this.errors = errors;
    this.botUsername = botUsername == null ? "" : botUsername;
  }

  // ------------------------------------------------------------------ plain text triggers

  /**
   * Handles messages that are not slash commands: a new v1 script ({@code script()...}),
   * a reply to a script card with new code, or a reply with "-" (remove).
   *
   * @return true when the message was consumed
   */
  public boolean handleText(TelegramMessageEntity entity) {
    String text = entity.getText();
    if (text == null) {
      return false;
    }
    if (text.startsWith("🧠 Фича «") && (forwardedFromUs(entity.getMessage())
        || text.contains("📦 /share "))) {
      var ctx = new CommandContext(entity, "", "");
      var marker = java.util.regex.Pattern.compile("📦 /share ([0-9a-f]{32})$").matcher(text);
      if (marker.find()) offerShare(ctx, marker.group(1));
      else ctx.reply("Это старый отчёт ИИ. В исходном чате ответьте на него командой /share "
          + "и выберите этот чат.");
      return true;
    }
    if (forwardedFromUs(entity.getMessage()) && ScriptViews.cardId(text) != null) {
      offerInstall(new CommandContext(entity, "", ""), entity.getMessage());
      return true;
    }
    Message replyTo = entity.getMessage().getReplyToMessage();
    LoadedScript replied = replyTo == null ? null : repliedScript(entity.getChatId(), replyTo);
    if (replied != null && (text.startsWith(GroovyDslEngine.PREFIX) || text.trim().equals("-"))) {
      CommandContext ctx = new CommandContext(entity, "", "");
      if (text.trim().equals("-")) {
        remove(ctx, replied);
      } else {
        edit(ctx, replied, text);
      }
      return true;
    }
    if (replyTo != null && text.startsWith(GroovyDslEngine.PREFIX)
        && replyTo.getText() != null && (replyTo.getText().startsWith(GroovyDslEngine.PREFIX)
        || ScriptViews.cardId(replyTo.getText()) != null)) {
      // legacy behaviour: replying to an unknown script message
      new CommandContext(entity, "", "").reply("Скрипт не найден");
      return true;
    }
    if (text.startsWith("script()")) {
      createGroovy(new CommandContext(entity, "", ""), text);
      return true;
    }
    return false;
  }

  /** Telegram itself sets the forward origin, so a card forwarded from us is genuine. */
  boolean forwardedFromUs(Message message) {
    User from = message.getForwardFrom();
    return from != null && Boolean.TRUE.equals(from.getIsBot())
        && (botUsername.isEmpty() || botUsername.equalsIgnoreCase(from.getUserName()));
  }

  /** A script card forwarded into a chat: offer to install its code there with one tap. */
  private void offerInstall(CommandContext ctx, Message card) {
    String text = card.getText();
    MessageEntity pre = card.getEntities() == null ? null : card.getEntities().stream()
        .filter(e -> "pre".equals(e.getType())).findFirst().orElse(null);
    if (pre == null) {
      ctx.reply("В пересланной карточке нет кода скрипта");
      return;
    }
    String code = text.substring(pre.getOffset(), pre.getOffset() + pre.getLength());
    String engine = "javascript".equals(pre.getLanguage()) ? ScriptRecord.ENGINE_JS
        : code.startsWith(GroovyDslEngine.PREFIX) ? ScriptRecord.ENGINE_GROOVY
        : ScriptRecord.ENGINE_JS;
    if (text.contains(ScriptViews.CUT_NOTE)) {
      String shown = code.endsWith("\n…") ? code.substring(0, code.length() - 2) : code;
      String full = runtime.find(ScriptViews.cardId(text)).map(s -> s.record().source())
          .filter(s -> s.startsWith(shown)).orElse(null);
      if (full == null) {
        ctx.reply("Код в карточке обрезан, а сам скрипт уже изменили или удалили. Попросите "
            + "автора прислать свежую карточку.");
        return;
      }
      code = full;
    }
    LoadedScript existing = runtime.findBySource(ctx.chatId(), code).orElse(null);
    if (existing != null) {
      ctx.reply("Такой скрипт уже есть в этом чате: #" + existing.record().id());
      return;
    }
    String token = token();
    pending.put(token, new PendingInstall(ctx.chatId(), engine, code));
    String language = ScriptRecord.ENGINE_JS.equals(engine) ? "JS v2" : "Groovy v1";
    ctx.reply("📥 Это скрипт (" + language + "). Установить его в этот чат? Автором станет "
            + "тот, кто нажмёт кнопку.",
        Keyboard.create().button("✅ Установить", "bp:in:" + token)
            .button("✖ Не надо", "bp:x").build());
  }

  private String token() {
    String alphabet = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < 12; i++) {
      sb.append(alphabet.charAt(random.nextInt(alphabet.length())));
    }
    return sb.toString();
  }

  private void install(CallbackQuery query, Message message, String token, AbsSender sender) {
    String chatId = String.valueOf(message.getChatId());
    PendingInstall install = pending.getIfPresent(token);
    if (install == null || !install.chatId().equals(chatId)) {
      Telegram.answer(sender, query.getId(), "Предложение устарело — перешлите карточку ещё раз",
          true);
      return;
    }
    try {
      LoadedScript script = runtime.create(chatId, install.engine(), install.source(),
          query.getFrom().getId(), null, null, "chat");
      pending.invalidate(token);
      runtime.rememberMessage(script.record().id(), message.getMessageId());
      Telegram.edit(sender, chatId, message.getMessageId(), views.card(script, null),
          views.cardKeyboard(script, false).build());
      Telegram.answer(sender, query.getId(), "Скрипт установлен", false);
    } catch (ScriptCompileException e) {
      Telegram.answer(sender, query.getId(), Html.truncate("Ошибка компиляции: "
          + e.getMessage(), 190), true);
    } catch (ScriptRuntime.LimitExceededException e) {
      Telegram.answer(sender, query.getId(), Html.truncate(e.getMessage(), 190), true);
    }
  }

  /** The script a bot message refers to: new style card or legacy raw script text. */
  LoadedScript repliedScript(String chatId, Message replyTo) {
    String text = replyTo.getText();
    String id = ScriptViews.cardId(text);
    if (id != null) {
      return runtime.find(id).filter(s -> s.record().chatId().equals(chatId)).orElse(null);
    }
    if (text != null && text.startsWith(GroovyDslEngine.PREFIX)) {
      return runtime.findBySource(chatId, text).orElse(null);
    }
    return null;
  }

  private void createGroovy(CommandContext ctx, String text) {
    // legacy: several scripts in one message separated by ";\n"
    for (String part : text.split(";\n")) {
      if (part.isEmpty() || !part.startsWith("script()")) {
        continue;
      }
      create(ctx, ScriptRecord.ENGINE_GROOVY, part);
    }
  }

  private void create(CommandContext ctx, String engine, String source) {
    try {
      LoadedScript script = runtime.create(ctx.chatId(), engine, source, ctx.userId(), null, null,
          "chat");
      runtime.rememberMessage(script.record().id(), ctx.message().getMessageId());
      sendCard(ctx, script);
    } catch (ScriptCompileException e) {
      ctx.reply("❌ Ошибка компиляции:\n" + Html.code(Html.truncate(e.getMessage(), 1500)));
    } catch (ScriptRuntime.LimitExceededException e) {
      ctx.reply("⚠️ " + Html.escape(e.getMessage()));
    }
  }

  /** Sends the script card; it starts with the "📜 #id" header so replies edit the script. */
  void sendCard(CommandContext ctx, LoadedScript script) {
    ctx.reply(views.card(script, null), views.cardKeyboard(script, false).build());
  }

  private void edit(CommandContext ctx, LoadedScript script, String source) {
    if (!views.canManage(script, ctx.chatId(), ctx.userId(), ctx.isPrivate())) {
      ctx.reply("Недостаточно прав на изменение скрипта: обратитесь к автору или администратору");
      return;
    }
    try {
      LoadedScript updated = runtime.replace(script.record().id(), source, ctx.userId());
      ctx.reply("✏️ Скрипт изменён");
      sendCard(ctx, updated);
    } catch (ScriptCompileException e) {
      ctx.reply("❌ Ошибка компиляции:\n" + Html.code(Html.truncate(e.getMessage(), 1500)));
    } catch (ScriptRuntime.LimitExceededException e) {
      ctx.reply("⚠️ " + Html.escape(e.getMessage()));
    }
  }

  private void remove(CommandContext ctx, LoadedScript script) {
    if (!views.canManage(script, ctx.chatId(), ctx.userId(), ctx.isPrivate())) {
      ctx.reply("Не хватает прав на удаление скрипта, обратитесь к администратору чата или "
          + "автору скрипта.");
      return;
    }
    views.archive(script, ctx.userId()).ifPresentOrElse(
        entry -> ctx.reply(views.deletion(entry), ScriptViews.restoreButton(entry.id()).build()),
        () -> ctx.reply("Скрипт изменился. Откройте /list ещё раз."));
  }

  // ------------------------------------------------------------------ slash commands

  public ChatCommand js(ChatCommand help) {
    return new ChatCommand() {
      @Override
      public List<String> names() {
        return List.of("js");
      }

      @Override
      public String description() {
        return "скрипт на JavaScript (v2): /js код · без кода — справка";
      }

      @Override
      public boolean consumes() {
        return true;
      }

      @Override
      public void handle(CommandContext ctx) throws Exception {
        String code = ctx.args().strip();
        if (code.isEmpty()) {
          help.handle(ctx);
          return;
        }
        Message replyTo = ctx.replyTo();
        LoadedScript replied = replyTo == null ? null : repliedScript(ctx.chatId(), replyTo);
        if (replied != null && ScriptRecord.ENGINE_JS.equals(replied.record().engine())) {
          edit(ctx, replied, code);
        } else {
          create(ctx, ScriptRecord.ENGINE_JS, code);
        }
      }
    };
  }

  public ChatCommand shareCommand() {
    return simple("share", "ответьте на карточку или отчёт ИИ, чтобы выбрать чат", ctx -> {
      if (!ctx.args().isBlank()) {
        offerShare(ctx, ctx.args().strip().split("\\s+", 2)[0]);
        return;
      }
      Message reply = ctx.replyTo();
      LoadedScript script = reply == null ? null : repliedScript(ctx.chatId(), reply);
      List<LoadedScript> scripts = script == null ? List.of() : List.of(script);
      if (reply != null && reply.getText() != null && scripts.isEmpty()) {
        var marker = java.util.regex.Pattern.compile("^🧠 Фича «(.+?)» (?:установлена|обновлена)")
            .matcher(reply.getText());
        if (marker.find()) {
          scripts = runtime.list(ctx.chatId()).stream()
              .filter(s -> marker.group(1).equals(s.record().feature())).toList();
        }
      }
      if (scripts.isEmpty()) {
        ctx.reply("Ответьте /share на карточку или отчёт ИИ в исходном чате. "
            + "Также можно открыть /list и нажать «Поделиться».");
        return;
      }
      String token = runtime.share(scripts);
      ctx.reply("📦 <b>" + Html.escape(ScriptViews.shareTitle(scripts)) + "</b> · скриптов "
          + scripts.size() + "\nВыберите чат с ботом и нажмите на результат поиска. "
          + "Или отправьте туда команду\n" + Html.code("/share " + token),
          Keyboard.create().share(token).build());
    });
  }

  private void offerShare(CommandContext ctx, String token) {
    var scripts = runtime.shared(token);
    if (scripts.isEmpty()) {
      ctx.reply("Ссылка устарела или скрипт изменён. Попросите отправить его заново из /list.");
      return;
    }
    if (scripts.stream().anyMatch(s -> ctx.chatId().equals(s.record().chatId()))) {
      ctx.reply("Этот скрипт уже в этом чате. Нажмите «Поделиться» и выберите другой чат с ботом.",
          Keyboard.create().share(token).build());
      return;
    }
    String key = token + ":" + ctx.chatId();
    StringBuilder text = new StringBuilder("📦 <b>")
        .append(Html.escape(ScriptViews.shareTitle(scripts))).append("</b> · скриптов ")
        .append(scripts.size()).append("\n");
    for (var script : scripts.stream().limit(8).toList()) {
      text.append("\n• ").append(Html.escape(Html.truncate(
          ScriptDescriber.describe(script).title(), 80)))
          .append(script.record().enabled() ? "" : " (выключен)");
    }
    if (scripts.size() > 8) text.append("\n… и ещё ").append(scripts.size() - 8);
    ctx.reply(text + "\n\nПроверьте код. Скрипты будут работать с правами того, кто нажмёт "
            + "«Установить». Настройки /put и сохранённые данные нужно задать заново.",
        Keyboard.create().button("📄 Код", "bp:src:" + key).button("✅ Установить", "bp:take:" + key)
            .row().button("Отмена", "bp:x").build());
  }

  private void receiveShare(CallbackQuery query, Message message, String[] parts, AbsSender sender) {
    String chat = String.valueOf(message.getChatId());
    if (parts.length != 4 || !parts[3].equals(chat)) return;
    String token = parts[2];
    if ("src".equals(parts[1])) {
      var scripts = runtime.shared(token);
      if (scripts.isEmpty()) {
        Telegram.answer(sender, query.getId(), "Ссылка устарела. Попросите новую.", true);
        return;
      }
      StringBuilder code = new StringBuilder();
      for (var script : scripts) {
        var r = script.record();
        code.append("// ").append(r.engine()).append(" · ").append(r.id())
            .append("\n").append(r.source()).append("\n\n");
      }
      Telegram.sendDocument(sender, chat, "scripts.txt", code.toString(),
          "Код для проверки перед установкой");
      return;
    }
    try {
      var installed = runtime.installShared(chat, query.getFrom().getId(), token);
      for (var s : installed) runtime.rememberMessage(s.record().id(), message.getMessageId());
      Keyboard buttons = Keyboard.create();
      for (var s : installed.stream().limit(8).toList()) {
        buttons.button("📜 " + Html.truncate(ScriptDescriber.describe(s).title(), 45),
            "bp:s:" + s.record().id()).row();
      }
      Telegram.edit(sender, chat, message.getMessageId(), "✅ Установлено · "
          + Html.escape(ScriptViews.shareTitle(installed)) + "\nСкриптов " + installed.size()
          + " · автор " + Html.code(query.getFrom().getId().toString())
          + "\nУправление и настройка секретов — /list и /put",
          buttons.share(runtime.share(installed)).build());
    } catch (ScriptCompileException | ScriptRuntime.LimitExceededException e) {
      Telegram.answer(sender, query.getId(), Html.truncate(e.getMessage(), 190), true);
    }
  }

  public ChatCommand removeCommand() {
    return simple("remove", null, ctx -> {
      Message replyTo = ctx.replyTo();
      LoadedScript script = replyTo == null ? null : repliedScript(ctx.chatId(), replyTo);
      if (script == null) {
        ctx.reply("Ответьте командой /remove на сообщение со скриптом (или откройте его в /list)");
        return;
      }
      remove(ctx, script);
    });
  }

  /** Reply to a bot message: which script sent it (card with edit, delete and editor buttons). */
  public ChatCommand whoCommand() {
    return simple("who", "в ответ на сообщение бота — какой скрипт его прислал", ctx -> {
      Message replyTo = ctx.replyTo();
      if (replyTo == null) {
        ctx.reply("Ответьте командой /who на сообщение бота — пришлю скрипт, который его "
            + "отправил, с кнопками редактирования и удаления.");
        return;
      }
      LoadedScript card = repliedScript(ctx.chatId(), replyTo);
      if (card != null) {
        sendCard(ctx, card);
        return;
      }
      if (replyTo.getFrom() == null || !Boolean.TRUE.equals(replyTo.getFrom().getIsBot())) {
        ctx.reply("Это сообщение написал не бот. Ответьте /who на сообщение бота.");
        return;
      }
      SentMessageStore store = SentMessages.store();
      String scriptId = store == null ? null
          : store.scriptFor(ctx.chatId(), replyTo.getMessageId()).orElse(null);
      if (scriptId == null) {
        ctx.reply("🤷 Не знаю, какой скрипт это отправил: сообщение старше 30 дней, отправлено "
            + "до обновления бота или это ответ самого бота (команды, ИИ).");
        return;
      }
      LoadedScript script = runtime.find(scriptId).orElse(null);
      if (script == null) {
        runtime.trash(ctx.chatId()).stream().filter(d -> scriptId.equals(d.id())).findFirst()
            .ifPresentOrElse(d -> ctx.reply(views.deletion(d), ScriptViews.restoreButton(d.id()).build()),
                () -> ctx.reply("Это сообщение отправил скрипт, но его уже удалили."));
        return;
      }
      if (!script.record().chatId().equals(ctx.chatId())) {
        ctx.reply("Это сообщение прислал скрипт из другого чата — его можно посмотреть только там.");
        return;
      }
      sendCard(ctx, script);
    });
  }

  public ChatCommand trashCommand() {
    return simple("trash", "корзина чата — восстановить скрипты за 30 дней", ctx ->
        trashPage(ctx.sender(), ctx.chatId(), ctx.userId(), null, 0));
  }

  private void trashPage(AbsSender sender, String chat, long user, Integer message, int page) {
    boolean admin = views.permissions().isChatAdmin(chat, user);
    var items = runtime.trash(chat).stream()
        .filter(d -> admin || d.script().ownerId() == user).toList();
    int start = Math.min(Math.max(0, page), Math.max(0, (items.size() - 1) / 6)) * 6;
    Keyboard keys = Keyboard.create();
    StringBuilder text = new StringBuilder("🗑 <b>Корзина чата</b> · 30 дней\n");
    if (items.isEmpty()) text.append("Нет доступных для восстановления скриптов.");
    else text.append("Выберите скрипт, чтобы посмотреть сведения и восстановить его.\n");
    for (int i = start; i < Math.min(start + 6, items.size()); i++) {
      Deleted entry = items.get(i);
      String title = Html.truncate(entry.title(), 48);
      text.append("\n").append(i + 1).append(". ").append(Html.escape(title))
          .append(" · ").append(views.formatTime(entry.at()));
      keys.button((i + 1) + ". " + title, "bp:trash:item:" + entry.id()).row();
    }
    if (start > 0) keys.button("‹ Назад", "bp:trash:" + (start / 6 - 1));
    if (start + 6 < items.size()) keys.button("Далее ›", "bp:trash:" + (start / 6 + 1));
    keys.row().button("✖ Закрыть", "bp:x");
    if (message == null) Telegram.send(sender, chat, text.toString(), keys.build(), null);
    else Telegram.edit(sender, chat, message, text.toString(), keys.build());
  }

  private void trashAction(CallbackQuery query, Message message, String[] parts, AbsSender sender) {
    String chat = String.valueOf(message.getChatId());
    long user = query.getFrom().getId();
    if (parts.length < 3) return;
    if (parts[1].equals("trash") && parts[2].matches("[0-9]{1,7}")) {
      trashPage(sender, chat, user, message.getMessageId(), Integer.parseInt(parts[2]));
      return;
    }
    String id = parts[parts.length - 1];
    var entry = runtime.trash(chat).stream().filter(d -> d.id().equals(id)).findFirst().orElse(null);
    if (entry == null) {
      Telegram.answer(sender, query.getId(), "Уже восстановлено или прошло 30 дней.", true);
      return;
    }
    if (entry.script().ownerId() != user && !views.permissions().isChatAdmin(chat, user)) {
      Telegram.answer(sender, query.getId(), "Восстановить может автор или администратор чата.", true);
      return;
    }
    if (parts[1].equals("trash")) {
      Telegram.edit(sender, chat, message.getMessageId(), views.deletion(entry),
          ScriptViews.restoreButton(id).row().button("‹ Корзина", "bp:trash:0").build());
      return;
    }
    try {
      var restored = runtime.restore(chat, id, user);
      String note = restored.record().enabled() ? "Скрипт снова работает."
          : "Скрипт выключен. Проверьте код перед включением.";
      String text = "↩️ «" + Html.escape(Html.truncate(ScriptDescriber.describe(restored).title(), 80))
          + "» восстановлен как #" + restored.record().id() + " · автор "
          + Html.code(String.valueOf(user)) + "\n" + note;
      var sent = Telegram.send(sender, chat, text,
          Keyboard.create().button("📜 Открыть скрипт", "bp:s:" + restored.record().id()).build(),
          message.getMessageId());
      if (sent != null) runtime.rememberMessage(restored.record().id(), sent.getMessageId());
      Telegram.edit(sender, chat, message.getMessageId(), views.deletedSummary(entry)
          + "\n✅ Восстановлен как #" + restored.record().id(), null);
    } catch (ScriptCompileException | ScriptRuntime.LimitExceededException e) {
      Telegram.answer(sender, query.getId(), Html.truncate(e.getMessage(), 190), true);
    }
  }

  public ChatCommand clearCommand() {
    return simple("clear", "удалить все скрипты чата (с подтверждением)", ctx -> {
      if (!ctx.isPrivate() && !views.permissions().isChatAdmin(ctx.chatId(), ctx.userId())) {
        ctx.reply("Не хватает прав на очистку скриптов, обратитесь к администратору чата.");
        return;
      }
      int count = runtime.list(ctx.chatId()).size();
      if (count == 0) {
        ctx.reply("В чате нет скриптов");
        return;
      }
      ctx.reply("🧹 Удалить <b>все " + count + "</b> скриптов чата? Восстановление через /trash в течение 30 дней.",
          Keyboard.create().button("Да, удалить все", "bp:clr:" + ctx.userId())
              .button("Отмена", "bp:x").build());
    });
  }

  public ChatCommand logsCommand() {
    return simple("logs", "последние ошибки скриптов чата", ctx -> {
      List<ScriptError> recent = errors.recent(ctx.chatId(), 10);
      StringBuilder text = new StringBuilder("⚠️ <b>Ошибки скриптов</b>\n\n");
      if (recent.isEmpty()) {
        text.append("Ошибок нет 🎉");
      }
      for (ScriptError e : recent) {
        text.append("🕒 ").append(views.formatTime(e.at())).append(" · #").append(e.scriptId())
            .append(" ").append(Html.escape(Html.truncate(e.scriptTitle(), 50))).append('\n')
            .append(Html.code(Html.truncate(e.message(), 400))).append("\n\n");
      }
      ctx.send(text.toString(), Keyboard.create().button("Скрыть лог", "bp:x").build());
    });
  }

  public ChatCommand idCommand() {
    return new ChatCommand() {
      @Override
      public List<String> names() {
        return List.of("id");
      }

      @Override
      public String description() {
        return "ID чата или сообщения (в ответ на сообщение)";
      }

      @Override
      public boolean consumes() {
        return false;
      }

      @Override
      public void handle(CommandContext ctx) {
        Message replyTo = ctx.replyTo();
        if (replyTo != null) {
          ctx.send(Html.code(String.valueOf(replyTo.getMessageId())), null);
        } else {
          ctx.send(Html.code(ctx.chatId()), null);
        }
      }
    };
  }

  @Override
  public Set<String> prefixes() {
    return Set.of("clr", "in", "take", "src", "restore", "trash");
  }

  @Override
  public void handle(CallbackQuery query, Message message, String[] parts, AbsSender sender) {
    if (parts[1].equals("trash") || parts[1].equals("restore")) {
      trashAction(query, message, parts, sender);
      return;
    }
    if (parts[1].equals("take") || parts[1].equals("src")) {
      receiveShare(query, message, parts, sender);
      return;
    }
    if (parts[1].equals("in")) {
      install(query, message, parts.length > 2 ? parts[2] : "", sender);
      return;
    }
    String chatId = String.valueOf(message.getChatId());
    long userId = query.getFrom().getId();
    boolean privateChat = message.getChat() != null && message.getChat().isUserChat();
    if (!privateChat && !views.permissions().isChatAdmin(chatId, userId)) {
      Telegram.answer(sender, query.getId(), "Только администратор чата может удалить все скрипты",
          true);
      return;
    }
    long removed = runtime.list(chatId).stream()
        .filter(s -> views.archive(s, userId).isPresent()).count();
    Telegram.edit(sender, chatId, message.getMessageId(), "🧹 Скрипты очищены (" + removed + ")"
        + "\nВосстановление в течение 30 дней — /trash",
        null);
  }

  interface Body {
    void run(CommandContext ctx) throws Exception;
  }

  static ChatCommand simple(String name, String description, Body body) {
    return new ChatCommand() {
      @Override
      public List<String> names() {
        return List.of(name);
      }

      @Override
      public String description() {
        return description;
      }

      @Override
      public void handle(CommandContext ctx) throws Exception {
        body.run(ctx);
      }
    };
  }
}
