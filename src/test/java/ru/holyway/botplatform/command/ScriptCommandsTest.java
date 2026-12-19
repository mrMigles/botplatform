package ru.holyway.botplatform.command;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.methods.send.SendDocument;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import ru.holyway.botplatform.runtime.RuntimeTestSupport;
import ru.holyway.botplatform.runtime.ScriptRuntime.LoadedScript;
import ru.holyway.botplatform.scripting.engine.groovy.GroovyDslEngine;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngine;
import ru.holyway.botplatform.scripting.engine.ScriptEvent;
import ru.holyway.botplatform.telegram.TelegramMessageEntity;

import org.mockito.ArgumentCaptor;
import org.telegram.telegrambots.meta.api.methods.AnswerInlineQuery;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.inlinequery.InlineQuery;
import org.telegram.telegrambots.meta.api.objects.inlinequery.result.InlineQueryResultArticle;
import org.telegram.telegrambots.meta.api.objects.inlinequery.inputmessagecontent.InputTextMessageContent;
import ru.holyway.botplatform.scripting.ExamplesCatalog;
import ru.holyway.botplatform.scripting.ScriptCatalog;
import ru.holyway.botplatform.storage.memory.MemoryCatalogStore;
import ru.holyway.botplatform.telegram.InlineCatalog;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static ru.holyway.botplatform.command.CommandHarness.*;
import static ru.holyway.botplatform.runtime.RuntimeTestSupport.CHAT;

class ScriptCommandsTest {

  static final GroovyDslEngine GROOVY = new GroovyDslEngine();
  static final JsScriptEngine JS = new JsScriptEngine(RuntimeTestSupport.properties(100, 20000));

  static final String NOTHING = "script().when(any()).then(nothing())";

  CommandHarness h;

  @AfterAll
  static void close() {
    JS.close();
  }

  @BeforeEach
  void setUp() throws Exception {
    h = new CommandHarness(GROOVY, JS);
  }

  LoadedScript only() {
    assertEquals(1, h.runtime.list(CHAT).size());
    return h.runtime.list(CHAT).get(0);
  }

  // ------------------------------------------------------------- create

  @Test
  void scriptTextCreatesScriptAndRepliesWithCard() {
    assertTrue(h.say(OWNER, NOTHING));
    LoadedScript s = only();
    assertEquals(OWNER, s.record().ownerId());
    assertEquals("groovy", s.record().engine());
    SendMessage card = h.lastSent();
    assertTrue(card.getText().startsWith("📜 #" + s.record().id()), card.getText());
    assertEquals(CHAT, card.getChatId());
    assertEquals(1, card.getReplyToMessageId());
    assertTrue(CommandHarness.callbackData(card.getReplyMarkup())
        .containsAll(List.of("bp:t:" + s.record().id(), "bp:d:" + s.record().id(),
            "bp:c:" + s.record().id(), "bp:e:" + s.record().id(), "bp:x")));
  }

  @Test
  void severalLegacyScriptsInOneMessage() {
    h.say(OWNER, "script().when(message.text.eq(\"a\")).then(nothing());\n"
        + "script().when(message.text.eq(\"b\")).then(nothing())");
    assertEquals(2, h.runtime.list(CHAT).size());
    assertEquals(2, h.sent().size());
  }

  @Test
  void compileErrorReplyAndNothingStored() {
    assertTrue(h.say(OWNER, "script().when("));
    assertTrue(h.lastSent().getText().contains("Ошибка компиляции"), h.lastSent().getText());
    assertTrue(h.runtime.list(CHAT).isEmpty());
  }

  @Test
  void duplicateIsRejectedWithWarning() {
    h.say(OWNER, NOTHING);
    h.say(OWNER, NOTHING);
    assertEquals(1, h.runtime.list(CHAT).size());
    assertTrue(h.lastSent().getText().startsWith("⚠️"));
    assertTrue(h.lastSent().getText().contains("уже существует"));
  }

  @Test
  void plainTextIsNotConsumed() {
    assertFalse(h.say(OWNER, "hello"));
    assertTrue(h.sent().isEmpty());
  }

  @Test
  void jsCommandCreatesJsScript() {
    assertTrue(h.say(OWNER, "/js on.text('hi', m => m.reply('x'))"));
    LoadedScript s = only();
    assertEquals("js", s.record().engine());
    assertTrue(h.lastSent().getText().startsWith("📜 #" + s.record().id()));
    assertTrue(h.lastSent().getText().contains("JS v2"));
  }

  @Test
  void jsCommandCompileErrorAndHelp() {
    assertTrue(h.say(OWNER, "/js const x = 1"));
    assertTrue(h.lastSent().getText().contains("Ошибка компиляции"));
    assertTrue(h.runtime.list(CHAT).isEmpty());

    h.say(OWNER, "/js");
    assertEquals(1, h.helpCalls);
    assertEquals("JS HELP", h.lastSent().getText());
    h.say(OWNER, "/js   ");
    assertEquals(2, h.helpCalls);
  }

  @Test
  void jsCommandReplyToJsCardEditsButGroovyCardCreatesNew() {
    h.say(OWNER, "/js on.text('hi', m => m.reply('x'))");
    LoadedScript js = only();
    String jsCard = h.views.card(js, null);
    h.reply(OWNER, jsCard, "/js on.text('hi', m => m.reply('changed'))");
    assertEquals(1, h.runtime.list(CHAT).size());
    assertTrue(h.runtime.find(js.record().id()).orElseThrow().record().source()
        .contains("changed"));

    h.say(OWNER, NOTHING);
    LoadedScript groovy = h.runtime.list(CHAT).stream()
        .filter(s -> s.record().engine().equals("groovy")).findFirst().orElseThrow();
    h.reply(OWNER, h.views.card(groovy, null), "/js on.text('a', m => m.reply('b'))");
    assertEquals(3, h.runtime.list(CHAT).size());
  }

  // ------------------------------------------------------------- reply edit / remove

  @Test
  void replyToCardWithCodeEditsScript() {
    h.say(OWNER, NOTHING);
    LoadedScript s = only();
    String card = h.lastSent().getText();
    String newSource = "script().when(any()).then(message.send(\"edited\"))";
    assertTrue(h.reply(OWNER, card, newSource));
    LoadedScript after = only();
    assertEquals(s.record().id(), after.record().id());
    assertEquals(newSource, after.record().source());
    List<SendMessage> sent = h.sent();
    assertTrue(sent.get(sent.size() - 2).getText().contains("Скрипт изменён"));
    assertTrue(sent.get(sent.size() - 1).getText().startsWith("📜 #" + s.record().id()));
  }

  @Test
  void whoFindsTheScriptBehindABotMessage() throws Exception {
    ru.holyway.botplatform.storage.memory.MemorySentMessageStore store =
        new ru.holyway.botplatform.storage.memory.MemorySentMessageStore();
    ru.holyway.botplatform.runtime.SentMessages.install(store);
    try {
      LoadedScript s = h.runtime.create(CHAT, "js", "on.text('ping', m => m.reply('pong'))",
          OWNER, null, null, "chat");
      store.record(CHAT, 555, s.record().id());
      org.telegram.telegrambots.meta.api.objects.Message bot =
          ru.holyway.botplatform.runtime.RuntimeTestSupport.message("pong", 1, 555);
      bot.getFrom().setIsBot(true);
      org.telegram.telegrambots.meta.api.objects.Message who =
          ru.holyway.botplatform.runtime.RuntimeTestSupport.message("/who", STRANGER, 556);
      who.setReplyToMessage(bot);
      h.router.handleMessage(new ru.holyway.botplatform.telegram.TelegramMessageEntity(who, null,
          h.sender));
      assertTrue(h.lastSent().getText().startsWith("📜 #" + s.record().id()),
          h.lastSent().getText());

      bot.setMessageId(557);
      h.router.handleMessage(new ru.holyway.botplatform.telegram.TelegramMessageEntity(who, null,
          h.sender));
      assertTrue(h.lastSent().getText().startsWith("🤷"), h.lastSent().getText());

      LoadedScript foreign = h.runtime.create("-100999", "js",
          "on.text('ping', m => m.reply('pong'))", OWNER, null, null, "chat");
      store.record(CHAT, 557, foreign.record().id());
      h.router.handleMessage(new ru.holyway.botplatform.telegram.TelegramMessageEntity(who, null,
          h.sender));
      assertFalse(h.lastSent().getText().contains(foreign.record().id()),
          "scripts of other chats stay private: " + h.lastSent().getText());
    } finally {
      ru.holyway.botplatform.runtime.SentMessages.install(null);
    }
  }

  @Test
  void adminMayEditSomeoneElsesScript() {
    h.say(OWNER, NOTHING);
    String card = h.lastSent().getText();
    h.reply(ADMIN, card, "script().when(any()).then(message.send(\"by admin\"))");
    assertTrue(only().record().source().contains("by admin"));
    // the new code is the admin's: it must not run with the original author's personal secrets
    assertEquals(ADMIN, only().record().ownerId());
  }

  @Test
  void strangerCannotEdit() {
    h.say(OWNER, NOTHING);
    String card = h.lastSent().getText();
    assertTrue(h.reply(STRANGER, card, "script().when(any()).then(message.send(\"hack\"))"));
    assertEquals(NOTHING, only().record().source());
    assertTrue(h.lastSent().getText().contains("Недостаточно прав"));
  }

  @Test
  void editWithBrokenCodeKeepsOldAndReportsError() {
    h.say(OWNER, NOTHING);
    String card = h.lastSent().getText();
    h.reply(OWNER, card, "script().when(");
    assertEquals(NOTHING, only().record().source());
    assertTrue(h.lastSent().getText().contains("Ошибка компиляции"));
  }

  @Test
  void replyDashRemovesScript() {
    h.say(OWNER, NOTHING);
    String card = h.lastSent().getText();
    assertTrue(h.reply(OWNER, card, "-"));
    assertTrue(h.runtime.list(CHAT).isEmpty());
    assertTrue(h.lastSent().getText().contains("Скрипт удалён"));
  }

  @Test
  void strangerCannotRemoveButAdminCan() {
    h.say(OWNER, NOTHING);
    String card = h.lastSent().getText();
    h.reply(STRANGER, card, " - ");
    assertEquals(1, h.runtime.list(CHAT).size());
    assertTrue(h.lastSent().getText().contains("Не хватает прав"));
    h.reply(ADMIN, card, "-");
    assertTrue(h.runtime.list(CHAT).isEmpty());
  }

  @Test
  void legacyReplyToRawScriptTextWorks() {
    h.say(OWNER, NOTHING);
    String edited = "script().when(any()).then(message.send(\"legacy edit\"))";
    // the old bot echoed the raw source; a reply to such a message edits the script
    assertTrue(h.reply(OWNER, NOTHING, edited));
    assertEquals(edited, only().record().source());
    assertTrue(h.reply(OWNER, edited, "-"));
    assertTrue(h.runtime.list(CHAT).isEmpty());
  }

  @Test
  void replyToUnknownScriptMessageReportsNotFound() {
    assertTrue(h.reply(OWNER, "script().when(any()).then(nothing())",
        "script().when(any()).then(message.send(\"x\"))"));
    assertEquals("Скрипт не найден", h.lastSent().getText());
    assertTrue(h.runtime.list(CHAT).isEmpty());
  }

  @Test
  void replyToCardOfAnotherChatIsNotFound() throws Exception {
    LoadedScript other = h.runtime.create("-777", "groovy", NOTHING, 1, null, null, "chat");
    String card = h.views.card(other, null);
    assertFalse(h.reply(OWNER, card, "-"), "a dash for an unknown card is just a chat message");
    assertTrue(h.reply(OWNER, card, "script().when(any()).then(message.send(\"x\"))"));
    assertEquals("Скрипт не найден", h.lastSent().getText());
    assertEquals(NOTHING, h.runtime.find(other.record().id()).orElseThrow().record().source());
  }

  @Test
  void replyToCardWithPlainTextIsIgnored() {
    h.say(OWNER, NOTHING);
    assertFalse(h.reply(OWNER, h.lastSent().getText(), "just a comment"));
    assertEquals(NOTHING, only().record().source());
  }

  @Test
  void removeCommandOnReply() {
    h.say(OWNER, NOTHING);
    String card = h.lastSent().getText();
    h.say(OWNER, "/remove");
    assertEquals(1, h.runtime.list(CHAT).size());
    assertTrue(h.lastSent().getText().contains("Ответьте командой /remove"));
    h.reply(OWNER, card, "/remove");
    assertTrue(h.runtime.list(CHAT).isEmpty());
  }

  // ------------------------------------------------------------- clear

  @Test
  void clearRequiresAdminInGroups() throws Exception {
    h.create(CommandHarness.groovy("a"), OWNER, null);
    assertTrue(h.say(STRANGER, "/clear"));
    assertTrue(h.lastSent().getText().contains("Не хватает прав"));
    assertEquals(1, h.runtime.list(CHAT).size());
  }

  @Test
  void clearAsksConfirmationAndOnlyAdminConfirms() throws Exception {
    h.create(CommandHarness.groovy("a"), OWNER, null);
    h.create(CommandHarness.groovy("b"), OWNER, null);
    h.say(ADMIN, "/clear");
    SendMessage ask = h.lastSent();
    assertTrue(ask.getText().contains("все 2"), ask.getText());
    assertEquals(List.of("bp:clr:" + ADMIN, "bp:x"), CommandHarness.callbackData(ask.getReplyMarkup()));
    assertEquals(2, h.runtime.list(CHAT).size());

    h.press(STRANGER, 1001, "bp:clr:" + ADMIN);
    assertEquals(2, h.runtime.list(CHAT).size());
    assertTrue(h.answerTexts().stream().anyMatch(t -> t.contains("Только администратор")));
    assertTrue(h.answers().stream().anyMatch(a -> Boolean.TRUE.equals(a.getShowAlert())));

    h.press(ADMIN, 1001, "bp:clr:" + ADMIN);
    assertTrue(h.runtime.list(CHAT).isEmpty());
    assertTrue(h.lastEdit().getText().contains("Скрипты очищены (2)"));
  }

  @Test
  void clearWithoutScripts() {
    h.say(ADMIN, "/clear");
    assertEquals("В чате нет скриптов", h.lastSent().getText());
  }

  @Test
  void clearInPrivateChatIsAllowedForTheUser() throws Exception {
    h.runtime.create("555", "groovy", NOTHING, 555, null, null, "chat");
    var m = RuntimeTestSupport.message(555, "private", "/clear", 555, 1);
    assertTrue(h.router.handleMessage(new TelegramMessageEntity(m, null, h.sender)));
    assertTrue(h.lastSent().getText().contains("все 1"));
  }

  // ------------------------------------------------------------- /logs, /id, card buttons

  @Test
  void logsShowsRecordedErrors() throws Exception {
    h.say(OWNER, "/logs");
    assertTrue(h.lastSent().getText().contains("Ошибок нет"));
    LoadedScript s = h.runtime.create(CHAT, "js",
        "on.text('hi', m => { throw new Error('kaboom') })", OWNER, null, null, "chat");
    h.runtime.dispatch(new ScriptEvent(ScriptEvent.Kind.MESSAGE, CHAT,
        RuntimeTestSupport.entity("hi", OWNER, h.sender)));
    h.say(OWNER, "/logs");
    assertTrue(h.lastSent().getText().contains("kaboom"), h.lastSent().getText());
    assertTrue(h.lastSent().getText().contains("#" + s.record().id()));
  }

  @Test
  void cardFileButtonSendsDocument() throws Exception {
    h.say(OWNER, NOTHING);
    String id = only().record().id();
    h.press(OWNER, 1001, "bp:c:" + id);
    verify(h.sender).execute(any(SendDocument.class));
  }

  @Test
  void errorsButtonListsScriptErrors() throws Exception {
    LoadedScript s = h.runtime.create(CHAT, "js",
        "on.text('hi', m => { throw new Error('oops-card') })", OWNER, null, null, "chat");
    h.runtime.dispatch(new ScriptEvent(ScriptEvent.Kind.MESSAGE, CHAT,
        RuntimeTestSupport.entity("hi", OWNER, h.sender)));
    h.press(OWNER, 1001, "bp:e:" + s.record().id());
    assertTrue(h.lastEdit().getText().contains("oops-card"));
  }

  // ------------------------------------------------------------- sharing

  /** What Telegram delivers when someone forwards a script card of {@code from}. */
  private static org.telegram.telegrambots.meta.api.objects.Message forwardedCard(String id,
      String shownCode, boolean cut, String from) {
    String head = "📜 #" + id + " · JS v2 · 🟢 работает\n🏷 Скрипт\n\n";
    String tail = cut ? "\n" + ScriptViews.CUT_NOTE : "";
    org.telegram.telegrambots.meta.api.objects.Message m =
        ru.holyway.botplatform.runtime.RuntimeTestSupport.message(head + shownCode + tail
            + "\nОтветьте на это сообщение новым кодом, чтобы изменить скрипт.", OWNER, 600);
    org.telegram.telegrambots.meta.api.objects.MessageEntity pre =
        new org.telegram.telegrambots.meta.api.objects.MessageEntity();
    pre.setType("pre");
    pre.setOffset(head.length());
    pre.setLength(shownCode.length());
    pre.setLanguage("javascript");
    m.setEntities(List.of(pre));
    org.telegram.telegrambots.meta.api.objects.User bot =
        new org.telegram.telegrambots.meta.api.objects.User(1L, from, true);
    bot.setUserName(from);
    m.setForwardFrom(bot);
    return m;
  }

  private String installTokenOfLastOffer() {
    List<String> data = CommandHarness.callbackData(h.lastSent().getReplyMarkup());
    return data.stream().filter(d -> d.startsWith("bp:in:")).findFirst().orElseThrow();
  }

  @Test
  void forwardedCardInstallsTheScriptWithOneTap() throws Exception {
    String code = "on.text('shared', m => m.reply('hi'))";
    LoadedScript original = h.runtime.create("-100999", "js", code, 7, null, null, "chat");
    assertTrue(h.router.handleMessage(new ru.holyway.botplatform.telegram.TelegramMessageEntity(
        forwardedCard(original.record().id(), code, false, "TestBot"), null, h.sender)));
    assertTrue(h.lastSent().getText().contains("Установить"), h.lastSent().getText());
    h.press(STRANGER, 700, installTokenOfLastOffer());
    LoadedScript installed = h.runtime.findBySource(CHAT, code).orElseThrow();
    assertEquals(STRANGER, installed.record().ownerId(), "whoever installs becomes the author");
    assertEquals("js", installed.record().engine());
    h.press(STRANGER, 700, installTokenOfLastOffer());
    assertEquals(1, h.runtime.list(CHAT).stream()
        .filter(s -> s.record().source().equals(code)).count(), "one tap installs once");
  }

  @Test
  void cutCardsInstallTheFullCodeAndForeignBotsAreIgnored() throws Exception {
    String code = "on.text('long', m => m.reply('x'))\n" + "// filler line\n".repeat(400);
    LoadedScript original = h.runtime.create("-100999", "js", code, 7, null, null, "chat");
    String shown = code.substring(0, 1000) + "\n…";
    assertFalse(h.router.handleMessage(new ru.holyway.botplatform.telegram.TelegramMessageEntity(
        forwardedCard(original.record().id(), shown, true, "EvilBot"), null, h.sender)));
    h.router.handleMessage(new ru.holyway.botplatform.telegram.TelegramMessageEntity(
        forwardedCard(original.record().id(), shown, true, "TestBot"), null, h.sender));
    h.press(OWNER, 700, installTokenOfLastOffer());
    assertTrue(h.runtime.findBySource(CHAT, code).isPresent());
  }

  @Test
  void inlineResultsArePersonalAndResolveTheFullSelectedRevision() throws Exception {
    var store = new MemoryCatalogStore();
    var catalog = new ScriptCatalog(store, h.runtime, new ExamplesCatalog());
    var inline = new InlineCatalog(catalog, h.sender, h.runtime, h.views, "TestBot");
    h.router.register(inline);
    String source = "on.text('a', m => m.reply('b')) //" + "a".repeat(5000);
    var entry = catalog.save(null, OWNER, true, "Пример", "Секретный ёж", "js", source);
    assertTrue(catalog.search(STRANGER, "секретный").isEmpty());
    InlineQuery q = new InlineQuery();
    q.setFrom(RuntimeTestSupport.message("a", OWNER, 1).getFrom());
    q.setId("test");
    q.setQuery("ЕЖ секретный");
    Update update = new Update();
    update.setInlineQuery(q);
    inline.accept(update);
    var captor = ArgumentCaptor.forClass(AnswerInlineQuery.class);
    verify(h.sender).execute(captor.capture());
    var answer = captor.getValue();
    assertTrue(answer.getIsPersonal());
    assertEquals(0, answer.getCacheTime());
    assertEquals(1, answer.getResults().size());
    var article = (InlineQueryResultArticle) answer.getResults().getFirst();
    String command = ((InputTextMessageContent) article.getInputMessageContent()).getMessageText();
    assertFalse(command.contains("on.text"));
    assertTrue(h.say(STRANGER, command));
    assertTrue(h.runtime.list(CHAT).isEmpty());
    assertTrue(h.say(OWNER, command));
    assertEquals(source, only().record().source());
    assertEquals(entry.originFor(OWNER), only().record().origin());
    catalog.delete(entry);
    h.runtime.clear(CHAT);
    h.say(OWNER, command);
    assertTrue(h.runtime.list(CHAT).isEmpty());
  }

  @Test
  void catalogCountsDistinctOtherChatsAndDoesNotReseedDeletedEntries() throws Exception {
    var store = new MemoryCatalogStore();
    var catalog = new ScriptCatalog(store, h.runtime, new ExamplesCatalog());
    var example = catalog.find(OWNER, "js-hello").orElseThrow();
    catalog.delete(example);
    assertTrue(new ScriptCatalog(store, h.runtime, new ExamplesCatalog())
        .find(OWNER, example.id()).isEmpty());
    var entry = catalog.save(null, OWNER, false, "Я", "Тест", "js", example.source());
    h.runtime.create(CHAT, "js", example.source(), OWNER, null, null, entry.originFor(OWNER));
    assertEquals(0, catalog.search(OWNER, "Тест").stream()
        .filter(e -> e.id().equals(entry.id())).findFirst().orElseThrow().chats());
    for (String chat : List.of("-991", "-991", "-992")) {
      h.runtime.create(chat, "js", example.source() + " //" + h.runtime.all().size(),
          STRANGER, null, null, entry.originFor(STRANGER));
    }
    var first = catalog.search(OWNER, "").getFirst();
    assertEquals(entry.id(), first.id());
    assertEquals(2, first.chats());
  }

  private static String draft(InlineKeyboardMarkup keyboard) {
    var button = keyboard.getKeyboard().stream().flatMap(List::stream)
        .filter(b -> b.getText().contains("Поделиться")).findFirst().orElseThrow();
    assertNull(button.getSwitchInlineQuery());
    String prefix = "https://t.me/share/url?url=";
    assertTrue(button.getUrl().startsWith(prefix));
    assertTrue(button.getUrl().length() <= 2048);
    String encoded = button.getUrl().substring(prefix.length());
    assertFalse(encoded.contains("+") || encoded.contains("&") || encoded.contains("#"));
    return java.net.URLDecoder.decode(encoded, java.nio.charset.StandardCharsets.UTF_8);
  }

  private String lastDraft() {
    return draft((InlineKeyboardMarkup) h.lastSent().getReplyMarkup());
  }

  @Test
  void shareDraftRoundTripsCodeWithoutInlineModeOrToken() throws Exception {
    String source = "on.command('hello', m => {\n  m.reply('Привет + & # ? 100% @bot 👋')\n})";
    h.say(OWNER, "/js " + source);
    String command = lastDraft();
    assertEquals("/js " + source, command);
    String dest = "-1004321";
    var sent = RuntimeTestSupport.message(Long.parseLong(dest), "supergroup", command, STRANGER, 2);
    assertTrue(h.router.handleMessage(new TelegramMessageEntity(sent, null, h.sender)));
    var installed = h.runtime.findBySource(dest, source).orElseThrow();
    assertEquals(STRANGER, installed.record().ownerId());
    assertEquals(source, installed.record().source());
    h.reply(OWNER, h.views.card(only(), null), "/share");
    assertEquals(command, lastDraft());
    assertFalse(h.lastSent().getText().contains("/share "));
    h.say(OWNER, NOTHING);
    assertEquals(NOTHING, lastDraft());
  }

  @Test
  void oversizedAndDisabledScriptsDoNotGetTruncatedOrEnabled() throws Exception {
    String source = "on.text('long', m => m.reply('ok')) //" + "я".repeat(900);
    h.say(OWNER, "/js " + source);
    String fallback = lastDraft();
    assertTrue(fallback.startsWith("/share "));
    assertEquals(source, h.runtime.shared(fallback.substring(7)).getFirst().record().source());
    var off = h.runtime.setEnabled(h.create(NOTHING, OWNER, null).record().id(), false).orElseThrow();
    assertTrue(draft(h.views.cardKeyboard(off, false).build()).startsWith("/share "));
  }

  @Test
  void aiReportSharesThePlainCommandWithoutPostingCodeInSourceChat() throws Exception {
    var agent = new ru.holyway.botplatform.ai.AiAgentService(new ru.holyway.botplatform.ai.LlmClient() {
      public String describe() { return "fake"; }
      public String complete(String system, List<Turn> turns) {
        return """
            {"feature":"Пинг","summary":"Отвечает на /ping",
             "scripts":[{"name":"Ответ","code":"on.command('ping', m => m.reply('pong'))"}],
             "tests":[{"name":"ping","event":{"type":"message","text":"/ping"},
             "expect":{"actions":[{"type":"send","text_contains":"pong"}]}}]}
            """;
      }
    }, JS, h.runtime, new ru.holyway.botplatform.storage.memory.MemoryAiRequestStore(),
        null, h.permissions, h.fixture.stats, h.views, h.fixture.properties);
    try {
      h.router.register(agent);
      h.say(OWNER, "/ai сделай пинг");
      verify(h.sender, org.mockito.Mockito.timeout(15000).atLeast(2)).execute(
          any(org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText.class));
      var report = h.lastEdit();
      assertEquals("/js " + only().record().source(), draft(report.getReplyMarkup()));
      assertFalse(report.getText().contains("/share "));
      assertFalse(report.getText().contains("on.command"));
      assertEquals(1, h.sent().size());
      String undo = callbackData(report.getReplyMarkup()).stream()
          .filter(d -> d.startsWith("bp:ai:undo:")).findFirst().orElseThrow();
      h.press(OWNER, 1001, undo);
      assertTrue(h.runtime.list(CHAT).isEmpty());
      assertEquals(1001, h.runtime.trash(CHAT).getFirst().messageId());
      assertTrue(h.lastEdit().getText().contains("/trash"));
    } finally {
      agent.shutdown();
    }
  }

  @Test
  void shareOlderAiReportThroughNativePickerAndConfirmInDestination() throws Exception {
    String feature = "Погода";
    var first = h.create(CommandHarness.groovy("sun"), OWNER, feature);
    var second = h.create(CommandHarness.groovy("rain"), OWNER, feature);
    h.runtime.setEnabled(second.record().id(), false);
    h.reply(OWNER, "🧠 Фича «Погода» установлена ✅", "/share");
    String query = lastDraft();
    assertTrue(query.startsWith("/share "));
    assertFalse(h.lastSent().getText().contains("script()"));
    var inline = new InlineCatalog(null, h.sender, h.runtime, h.views, "TestBot");
    InlineQuery q = new InlineQuery();
    q.setQuery(query.substring(1));
    q.setId("picker");
    Update update = new Update();
    update.setInlineQuery(q);
    inline.accept(update);
    var answer = ArgumentCaptor.forClass(AnswerInlineQuery.class);
    verify(h.sender).execute(answer.capture());
    var article = (InlineQueryResultArticle) answer.getValue().getResults().getFirst();
    String command = ((InputTextMessageContent) article.getInputMessageContent()).getMessageText();
    assertEquals(query, command);
    String dest = "-1004321";
    var selected = RuntimeTestSupport.message(Long.parseLong(dest), "supergroup", command, OWNER, 2);
    h.router.handleMessage(new TelegramMessageEntity(selected, null, h.sender));
    assertTrue(h.runtime.list(dest).isEmpty());
    var data = CommandHarness.callbackData(h.lastSent().getReplyMarkup());
    String take = data.stream().filter(d -> d.startsWith("bp:take:")).findFirst().orElseThrow();
    assertTrue(take.length() <= 64);
    h.press(OWNER, 8, take);
    assertEquals(2, h.runtime.list(CHAT).size());
    h.pressIn(dest, STRANGER, 8, take);
    var installed = h.runtime.list(dest);
    assertEquals(2, installed.size());
    assertTrue(installed.stream().allMatch(s -> s.record().ownerId() == STRANGER
        && feature.equals(s.record().feature())));
    assertFalse(h.runtime.findBySource(dest, second.record().source()).orElseThrow().record().enabled());
    h.pressIn(dest, STRANGER, 8, take);
    assertEquals(2, h.runtime.list(dest).size());
    h.runtime.replace(first.record().id(), CommandHarness.groovy("changed"), OWNER);
    h.say(OWNER, command);
    assertTrue(h.lastSent().getText().contains("устарела"));
  }

  @Test
  void forwardingNewAndOldAiReportsAndDuplicatePreflight() throws Exception {
    var first = h.runtime.create("-777", "groovy", NOTHING, 81, "Quiz", "One", "ai");
    var second = h.runtime.create("-777", "groovy", CommandHarness.groovy("quiz"), 81,
        "Quiz", "Two", "ai");
    var report = forwardedCard("unused", "unused", false, "TestBot");
    report.setText("🧠 Фича «Quiz» установлена ✅");
    h.router.handleMessage(new TelegramMessageEntity(report, null, h.sender));
    assertTrue(h.lastSent().getText().contains("/share"));
    String token = h.runtime.share(List.of(first, second));
    report.setText(report.getText() + "\n📦 /share " + token);
    h.router.handleMessage(new TelegramMessageEntity(report, null, h.sender));
    assertTrue(h.lastSent().getText().contains("Quiz"));
    h.press(OWNER, 42, "bp:src:" + token + ":" + CHAT);
    verify(h.sender).execute(any(SendDocument.class));
    h.create(second.record().source(), ADMIN, null);
    h.press(OWNER, 42, "bp:take:" + token + ":" + CHAT);
    assertTrue(h.runtime.findBySource(CHAT, NOTHING).isEmpty());
    assertEquals(1, h.runtime.list(CHAT).size());
    h.runtime.delete(second.record().id());
    assertTrue(h.runtime.shared(token).isEmpty());
  }

  @Test
  void whoDeletionLeavesAReceiptAndCanBeRestoredOnceByTheAuthor() throws Exception {
    var sent = new ru.holyway.botplatform.storage.memory.MemorySentMessageStore();
    ru.holyway.botplatform.runtime.SentMessages.install(sent);
    try {
      h.say(OWNER, "/js on.command('quiz', m => m.reply('ok'))");
      String id = only().record().id();
      assertEquals("/js " + only().record().source(), lastDraft());
      sent.record(CHAT, 41, id);
      var bot = RuntimeTestSupport.message("quiz", 1, 41);
      bot.getFrom().setIsBot(true);
      var who = RuntimeTestSupport.message("/who", OWNER, 42);
      who.setReplyToMessage(bot);
      h.router.handleMessage(new TelegramMessageEntity(who, null, h.sender));
      h.press(OWNER, 43, "bp:d:" + id);
      h.press(OWNER, 43, "bp:D:" + id);
      SendMessage receipt = h.lastSent();
      assertEquals(1, receipt.getReplyToMessageId());
      assertTrue(receipt.getText().contains("https://t.me/c/500/1"));
      assertTrue(receipt.getText().contains("quiz"));
      assertTrue(receipt.getText().contains("/trash"));
      h.router.handleMessage(new TelegramMessageEntity(who, null, h.sender));
      assertEquals(receipt.getText(), h.lastSent().getText());
      String restore = "bp:restore:" + id;
      h.press(STRANGER, 44, restore);
      h.pressIn("-777", ADMIN, 44, restore);
      assertTrue(h.runtime.list(CHAT).isEmpty());
      h.say(OWNER, "/trash");
      assertTrue(h.lastSent().getText().contains("quiz"));
      h.press(OWNER, 44, restore);
      assertTrue(only().active());
      assertNotEquals(id, only().record().id());
      assertTrue(h.runtime.trash(CHAT).isEmpty());
      h.press(OWNER, 44, restore);
      assertEquals(1, h.runtime.list(CHAT).size());
    } finally {
      ru.holyway.botplatform.runtime.SentMessages.install(null);
    }
  }

  @Test
  void adminRestoreIsDisabledAndDuplicateDoesNotConsumeTrash() throws Exception {
    var script = h.create(NOTHING, OWNER, null);
    String id = script.record().id();
    h.press(ADMIN, 700, "bp:D:" + id);
    var duplicate = h.create(NOTHING, OWNER, null);
    h.press(ADMIN, 701, "bp:restore:" + id);
    assertEquals(1, h.runtime.trash(CHAT).size());
    h.runtime.delete(duplicate.record().id());
    h.press(ADMIN, 701, "bp:restore:" + id);
    assertEquals(ADMIN, only().record().ownerId());
    assertFalse(only().active());
    assertTrue(h.runtime.trash(CHAT).isEmpty());
  }

  @Test
  void expiredSharesAndTrashAreRejectedEvenBeforeTtlCleanup() throws Exception {
    var script = h.create(NOTHING, OWNER, null);
    String token = h.runtime.share(List.of(script));
    var old = java.time.Instant.now().minus(java.time.Duration.ofDays(31));
    var store = h.fixture.scripts;
    var share = store.share(token).orElseThrow();
    store.saveShare(new ru.holyway.botplatform.storage.ScriptStore.Share(
        token, CHAT, share.scripts(), old));
    assertTrue(h.runtime.shared(token).isEmpty());
    var deleted = h.views.archive(script, OWNER).orElseThrow();
    store.archive(new ru.holyway.botplatform.storage.ScriptStore.Deleted(
        deleted.id(), deleted.script(), deleted.title(), OWNER, old, null));
    assertTrue(h.runtime.trash(CHAT).isEmpty());
    h.press(OWNER, 5, "bp:restore:" + deleted.id());
    assertTrue(h.runtime.list(CHAT).isEmpty());
  }

  @Test
  void oldShareButtonUpgradesTheCardWithoutPostingCode() throws Exception {
    LoadedScript js = h.runtime.create(CHAT, "js", "on.text('a', m => m.reply('b'))", OWNER, null,
        null, "chat");
    h.press(STRANGER, 700, "bp:S:" + js.record().id());
    assertTrue(h.sent().isEmpty());
    assertTrue(h.answerTexts().stream().anyMatch(t -> t.contains("выберите чат")));
  }
}
