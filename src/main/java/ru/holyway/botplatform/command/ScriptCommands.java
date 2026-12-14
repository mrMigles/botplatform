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

import java.util.List;
import java.util.Set;

/**
 * Creating, editing and removing scripts from the chat, plus /clear, /logs and /id.
 */
public class ScriptCommands implements CallbackHandler {

  private final ScriptRuntime runtime;
  private final ScriptViews views;
  private final ErrorLogStore errors;

  public ScriptCommands(ScriptRuntime runtime, ScriptViews views, ErrorLogStore errors) {
    this.runtime = runtime;
    this.views = views;
    this.errors = errors;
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
    return Set.of("clr");
  }

  @Override
  public void handle(CallbackQuery query, Message message, String[] parts, AbsSender sender) {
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
