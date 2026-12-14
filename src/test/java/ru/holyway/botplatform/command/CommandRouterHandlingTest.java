package ru.holyway.botplatform.command;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.methods.commands.SetMyCommands;
import ru.holyway.botplatform.runtime.RuntimeTestSupport;
import ru.holyway.botplatform.scripting.engine.groovy.GroovyDslEngine;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngine;
import ru.holyway.botplatform.telegram.TelegramMessageEntity;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static ru.holyway.botplatform.command.CommandHarness.OWNER;
import static ru.holyway.botplatform.runtime.RuntimeTestSupport.CHAT;

/** CommandRouter.handleMessage / handleCallback behaviour (parsing lives in CommandRouterTest). */
class CommandRouterHandlingTest {

  static final GroovyDslEngine GROOVY = new GroovyDslEngine();
  static final JsScriptEngine JS = new JsScriptEngine(RuntimeTestSupport.properties(100, 20000));

  CommandHarness h;

  @AfterAll
  static void close() {
    JS.close();
  }

  @BeforeEach
  void setUp() throws Exception {
    h = new CommandHarness(GROOVY, JS);
  }

  @Test
  void informationalCommandsDoNotConsume() {
    assertFalse(h.say(OWNER, "/help"));
    assertEquals("COMMANDS", h.lastSent().getText().substring(h.lastSent().getText().length() - 8));
    assertFalse(h.say(OWNER, "/start"));
    assertFalse(h.say(OWNER, "/id"));
    assertEquals("<code>" + CHAT + "</code>", h.lastSent().getText());
  }

  @Test
  void startDeepLinkGoesToItsHandler() {
    java.util.List<String> args = new java.util.ArrayList<>();
    h.router.registerStart("web", ctx -> args.add(ctx.args()));
    assertTrue(h.say(OWNER, "/start web_-100_abc"));
    assertEquals(java.util.List.of("web_-100_abc"), args);
    assertFalse(h.say(OWNER, "/start other_1"), "unknown deep links fall back to /start");
    assertEquals(1, args.size());
  }

  @Test
  void idOfRepliedMessage() {
    var replyTo = RuntimeTestSupport.message("x", 1, 321);
    var m = RuntimeTestSupport.message("/id", OWNER, 2);
    m.setReplyToMessage(replyTo);
    assertFalse(h.router.handleMessage(new TelegramMessageEntity(m, null, h.sender)));
    assertEquals("<code>321</code>", h.lastSent().getText());
  }

  @Test
  void managementCommandsConsume() {
    assertTrue(h.say(OWNER, "/list"));
    assertTrue(h.say(OWNER, "/logs"));
    assertTrue(h.say(OWNER, "/remove"));
    assertTrue(h.say(OWNER, "/js"));
    assertTrue(h.say(OWNER, "/clear"));
  }

  @Test
  void commandsAreCaseInsensitiveAndAcceptOwnBotSuffix() {
    assertTrue(h.say(OWNER, "/LIST"));
    assertEquals(1, h.sent().size());
    assertTrue(h.say(OWNER, "/list@TestBot"));
    assertTrue(h.say(OWNER, "/list@testbot"));
    assertEquals(3, h.sent().size());
  }

  @Test
  void commandForAnotherBotIsNotHandled() {
    assertFalse(h.say(OWNER, "/list@OtherBot"));
    assertFalse(h.say(OWNER, "/help@OtherBot"));
    assertTrue(h.sent().isEmpty());
  }

  @Test
  void unknownCommandPassesThroughToScripts() {
    assertFalse(h.say(OWNER, "/nonexistent arg"));
    assertTrue(h.sent().isEmpty());
  }

  @Test
  void scriptTextIsHandledByScriptCommands() {
    assertTrue(h.say(OWNER, "script().when(any()).then(nothing())"));
    assertEquals(1, h.runtime.list(CHAT).size());
    assertFalse(h.say(OWNER, "script is a word"));
  }

  @Test
  void commandWithPrefixedTextInsideIsPlainText() {
    assertFalse(h.say(OWNER, " /list"));
    assertFalse(h.say(OWNER, "hey /list"));
    assertTrue(h.sent().isEmpty());
  }

  @Test
  void captionOnlyMessageActsAsText() {
    var m = RuntimeTestSupport.message(null, OWNER, 5);
    m.setCaption("/list");
    assertTrue(h.router.handleMessage(new TelegramMessageEntity(m, null, h.sender)));
    assertEquals(1, h.sent().size());
  }

  @Test
  void failingCommandIsReportedAndConsumed() {
    h.router.register(new ChatCommand() {
      @Override
      public List<String> names() {
        return List.of("boom");
      }

      @Override
      public String description() {
        return "explodes <b>";
      }

      @Override
      public void handle(CommandContext ctx) {
        throw new IllegalStateException("bad <thing>");
      }
    });
    assertTrue(h.say(OWNER, "/boom"));
    assertTrue(h.lastSent().getText().startsWith("😵 Ошибка: "));
    assertTrue(h.lastSent().getText().contains("bad &lt;thing&gt;"), h.lastSent().getText());
  }

  @Test
  void routerWithoutScriptCommandsIgnoresPlainText() {
    CommandRouter bare = new CommandRouter(null);
    var m = RuntimeTestSupport.message("script().when(any()).then(nothing())", OWNER, 1);
    assertFalse(bare.handleMessage(new TelegramMessageEntity(m, null, h.sender)));
  }

  @Test
  void callbackOwnership() {
    var q = new org.telegram.telegrambots.meta.api.objects.CallbackQuery();
    assertFalse(h.router.isOwnCallback(q));
    q.setData("coub_like");
    assertFalse(h.router.isOwnCallback(q));
    q.setData("bp:x");
    assertTrue(h.router.isOwnCallback(q));
  }

  @Test
  void successfulCallbackAlsoStopsTheSpinner() {
    h.press(OWNER, 1234, "bp:x");
    // delete + a trailing answer without text
    assertEquals(1, h.deletes().size());
    assertEquals(1, h.answers().size());
    assertNull(h.answers().get(0).getText());
  }

  @Test
  void callbackWithoutMessageIsStale() {
    var q = new org.telegram.telegrambots.meta.api.objects.CallbackQuery();
    q.setId("cb");
    q.setData("bp:x");
    h.router.handleCallback(q, h.sender);
    assertEquals(List.of("Кнопка устарела"), h.answerTexts());
  }

  @Test
  void failingCallbackHandlerAnswersWithAlert() {
    h.router.registerCallbacks(new CallbackHandler() {
      @Override
      public java.util.Set<String> prefixes() {
        return java.util.Set.of("bad");
      }

      @Override
      public void handle(org.telegram.telegrambots.meta.api.objects.CallbackQuery query,
                         org.telegram.telegrambots.meta.api.objects.Message message,
                         String[] parts, org.telegram.telegrambots.meta.bots.AbsSender sender) {
        throw new IllegalArgumentException("nope");
      }
    });
    h.press(OWNER, 1, "bp:bad:1");
    assertEquals(List.of("Ошибка: nope"), h.answerTexts());
    assertTrue(h.answers().get(0).getShowAlert());
    assertEquals(1, h.answers().size());
  }

  @Test
  void describeListsDescribedCommandsOnce() {
    String text = h.router.describe();
    assertTrue(text.startsWith("<b>Команды</b>"));
    assertTrue(text.contains("/help — "));
    assertTrue(text.contains("/list — "));
    assertTrue(text.contains("/clear — "));
    assertEquals(1, text.split("/list — ", -1).length - 1, "alias /find must not duplicate");
    assertFalse(text.contains("/jshelp"));
    assertFalse(text.contains("/find"));
  }

  @Test
  void publishMenuSendsSetMyCommands() throws Exception {
    h.router.publishMenu(h.sender);
    verify(h.sender).execute(any(SetMyCommands.class));
  }
}
