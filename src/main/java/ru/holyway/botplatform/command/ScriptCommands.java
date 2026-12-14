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
            + "автора прислать свежую карточку или «📤 Поделиться».");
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
      Telegram.edit(sender, chatId, message.getMessageId(), views.card(script, null),
          ScriptViews.cardKeyboard(script, false).build());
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
      sendCard(ctx, script);
    } catch (ScriptCompileException e) {
      ctx.reply("❌ Ошибка компиляции:\n" + Html.code(Html.truncate(e.getMessage(), 1500)));
    } catch (ScriptRuntime.LimitExceededException e) {
      ctx.reply("⚠️ " + Html.escape(e.getMessage()));
    }
  }

  /** Sends the script card; it starts with the "📜 #id" header so replies edit the script. */
  void sendCard(CommandContext ctx, LoadedScript script) {
    ctx.reply(views.card(script, null), ScriptViews.cardKeyboard(script, false).build());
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
    runtime.delete(script.record().id());
    ctx.reply("Скрипт удален");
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
        ctx.reply("Это сообщение отправил скрипт, но его уже удалили.");
        return;
      }
      if (!script.record().chatId().equals(ctx.chatId())) {
        ctx.reply("Это сообщение прислал скрипт из другого чата — его можно посмотреть только там.");
        return;
      }
      sendCard(ctx, script);
    });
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
      ctx.reply("🧹 Удалить <b>все " + count + "</b> скриптов чата? Это необратимо.",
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
    return Set.of("clr", "in");
  }

  @Override
  public void handle(CallbackQuery query, Message message, String[] parts, AbsSender sender) {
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
    int removed = runtime.clear(chatId);
    Telegram.edit(sender, chatId, message.getMessageId(), "🧹 Скрипты очищены (" + removed + ")",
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
