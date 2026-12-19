package ru.holyway.botplatform.command;

import org.mockito.ArgumentCaptor;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.bots.AbsSender;
import ru.holyway.botplatform.runtime.PermissionService;
import ru.holyway.botplatform.runtime.RuntimeTestSupport;
import ru.holyway.botplatform.runtime.ScriptRuntime;
import ru.holyway.botplatform.scripting.engine.groovy.GroovyDslEngine;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngine;
import ru.holyway.botplatform.telegram.TelegramMessageEntity;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static ru.holyway.botplatform.runtime.RuntimeTestSupport.CHAT;

/** Real runtime + views + commands + router around a mocked Telegram sender. */
final class CommandHarness {

  static final long OWNER = 42;
  static final long STRANGER = 43;
  static final long ADMIN = 99;

  final RuntimeTestSupport.Fixture fixture;
  final ScriptRuntime runtime;
  final PermissionService permissions = mock(PermissionService.class);
  final ScriptViews views;
  final ScriptCommands commands;
  final ScriptListUi list;
  final CommandRouter router;
  final AbsSender sender;
  final AtomicInteger ids = new AtomicInteger(1000);
  int helpCalls;

  CommandHarness(GroovyDslEngine groovy, JsScriptEngine js) throws Exception {
    fixture = new RuntimeTestSupport.Fixture(groovy, js, 100, 20000);
    runtime = fixture.runtime;
    when(permissions.isChatAdmin(any(), org.mockito.ArgumentMatchers.anyLong())).thenAnswer(
        inv -> ((long) inv.getArgument(1)) == ADMIN
            || inv.getArgument(0).equals(String.valueOf((long) inv.getArgument(1))));
    views = new ScriptViews(fixture.statsStore, fixture.stats, permissions, fixture.properties, runtime);
    commands = new ScriptCommands(runtime, views, fixture.errors, "TestBot");
    list = new ScriptListUi(runtime, views, fixture.errors);
    router = new CommandRouter("TestBot")
        .register(HelpCommands.help(() -> "COMMANDS"))
        .register(commands.js(new ChatCommand() {
          @Override
          public List<String> names() {
            return List.of("jshelp");
          }

          @Override
          public String description() {
            return null;
          }

          @Override
          public void handle(CommandContext ctx) {
            helpCalls++;
            ctx.send("JS HELP", null);
          }
        }))
        .register(commands.shareCommand())
        .register(commands.trashCommand())
        .register(commands.removeCommand())
        .register(commands.whoCommand())
        .register(commands.clearCommand())
        .register(commands.logsCommand())
        .register(commands.idCommand())
        .register(list)
        .scriptCommands(commands);
    sender = mock(AbsSender.class);
    when(sender.execute(any(SendMessage.class))).thenAnswer(inv -> {
      SendMessage sm = inv.getArgument(0);
      Message m = new Message();
      m.setMessageId(ids.incrementAndGet());
      m.setText(sm.getText());
      m.setChat(RuntimeTestSupport.chat(Long.parseLong(sm.getChatId()), "supergroup"));
      return m;
    });
  }

  // ------------------------------------------------------------- input

  /** Routes a chat message; returns CommandRouter's "consumed" flag. */
  boolean say(long userId, String text) {
    return router.handleMessage(new TelegramMessageEntity(
        RuntimeTestSupport.message(text, userId, 1), null, sender));
  }

  /** A user replies to a bot message (given by its text) with {@code text}. */
  boolean reply(long userId, String botText, String text) {
    Message replyTo = RuntimeTestSupport.message(botText, 1, 77);
    Message m = RuntimeTestSupport.message(text, userId, 2);
    m.setReplyToMessage(replyTo);
    return router.handleMessage(new TelegramMessageEntity(m, null, sender));
  }

  /** A button press on a bot message with id {@code messageId} in the test chat. */
  void press(long userId, int messageId, String data) {
    pressIn(CHAT, userId, messageId, data);
  }

  void pressIn(String chat, long userId, int messageId, String data) {
    Message botMessage = RuntimeTestSupport.message(Long.parseLong(chat), "supergroup",
        "bot", 1, messageId);
    CallbackQuery query = new CallbackQuery();
    query.setId("cb-" + data);
    query.setData(data);
    query.setMessage(botMessage);
    User from = new User();
    from.setId(userId);
    from.setFirstName("U" + userId);
    from.setIsBot(false);
    query.setFrom(from);
    router.handleCallback(query, sender);
  }

  // ------------------------------------------------------------- output

  List<SendMessage> sent() {
    try {
      ArgumentCaptor<SendMessage> c = ArgumentCaptor.forClass(SendMessage.class);
      verify(sender, atLeast(0)).execute(c.capture());
      return c.getAllValues();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  SendMessage lastSent() {
    List<SendMessage> all = sent();
    return all.get(all.size() - 1);
  }

  List<EditMessageText> edits() {
    try {
      ArgumentCaptor<EditMessageText> c = ArgumentCaptor.forClass(EditMessageText.class);
      verify(sender, atLeast(0)).execute(c.capture());
      return c.getAllValues();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  EditMessageText lastEdit() {
    List<EditMessageText> all = edits();
    return all.get(all.size() - 1);
  }

  List<AnswerCallbackQuery> answers() {
    try {
      ArgumentCaptor<AnswerCallbackQuery> c = ArgumentCaptor.forClass(AnswerCallbackQuery.class);
      verify(sender, atLeast(0)).execute(c.capture());
      return c.getAllValues();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  List<DeleteMessage> deletes() {
    try {
      ArgumentCaptor<DeleteMessage> c = ArgumentCaptor.forClass(DeleteMessage.class);
      verify(sender, atLeast(0)).execute(c.capture());
      return c.getAllValues();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  /** The alert / toast texts of all callback answers (null text entries removed). */
  List<String> answerTexts() {
    return answers().stream().map(AnswerCallbackQuery::getText)
        .filter(java.util.Objects::nonNull).toList();
  }

  static List<String> callbackData(org.telegram.telegrambots.meta.api.objects.replykeyboard.ReplyKeyboard markup) {
    return ((InlineKeyboardMarkup) markup).getKeyboard().stream().flatMap(List::stream)
        .map(InlineKeyboardButton::getCallbackData).filter(java.util.Objects::nonNull).toList();
  }

  static List<String> labels(org.telegram.telegrambots.meta.api.objects.replykeyboard.ReplyKeyboard markup) {
    return ((InlineKeyboardMarkup) markup).getKeyboard().stream().flatMap(List::stream)
        .map(InlineKeyboardButton::getText).toList();
  }

  // ------------------------------------------------------------- data

  ScriptRuntime.LoadedScript create(String source, long owner, String feature) throws Exception {
    return runtime.create(CHAT, "groovy", source, owner, feature, null, "chat");
  }

  static String groovy(String marker) {
    return "script().when(message.text.eq(\"" + marker + "\")).then(nothing())";
  }
}
