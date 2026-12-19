package ru.holyway.botplatform.command;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import ru.holyway.botplatform.runtime.RuntimeTestSupport;
import ru.holyway.botplatform.runtime.ScriptRuntime.LoadedScript;
import ru.holyway.botplatform.scripting.engine.groovy.GroovyDslEngine;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngine;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static ru.holyway.botplatform.command.CommandHarness.*;
import static ru.holyway.botplatform.runtime.RuntimeTestSupport.CHAT;

class ScriptListUiTest {

  static final GroovyDslEngine GROOVY = new GroovyDslEngine();
  static final JsScriptEngine JS = new JsScriptEngine(RuntimeTestSupport.properties(100, 20000));

  /** The id the mocked Telegram gives to the first message the bot sends. */
  static final int FIRST_ID = 1001;

  CommandHarness h;
  private boolean previousWebEnabled;

  @AfterAll
  static void close() {
    JS.close();
  }

  @BeforeEach
  void setUp() throws Exception {
    // Spring web integration tests may have enabled the editor in this JVM.
    previousWebEnabled = ScriptViews.webEnabled();
    ScriptViews.setWebEnabled(false);
    h = new CommandHarness(GROOVY, JS);
  }

  @AfterEach
  void restoreEditorSetting() {
    ScriptViews.setWebEnabled(previousWebEnabled);
  }

  List<LoadedScript> make(int count) throws Exception {
    java.util.ArrayList<LoadedScript> result = new java.util.ArrayList<>();
    for (int i = 0; i < count; i++) {
      result.add(h.create(CommandHarness.groovy("m" + i), OWNER, null));
    }
    return result;
  }

  static long scriptButtons(List<String> data) {
    return data.stream().filter(d -> d.startsWith("bp:s:")).count();
  }

  // ------------------------------------------------------------- /list

  @Test
  void emptyList() {
    assertTrue(h.say(OWNER, "/list"));
    SendMessage m = h.lastSent();
    assertTrue(m.getText().contains("Скриптов пока нет"));
    assertEquals(List.of("bp:x"), CommandHarness.callbackData(m.getReplyMarkup()));
  }

  @Test
  void listIsOneMessageWithScriptButtons() throws Exception {
    List<LoadedScript> scripts = make(3);
    h.say(OWNER, "/list");
    assertEquals(1, h.sent().size());
    SendMessage m = h.lastSent();
    assertTrue(m.getText().contains("3 шт."));
    List<String> data = CommandHarness.callbackData(m.getReplyMarkup());
    for (LoadedScript s : scripts) {
      assertTrue(data.contains("bp:s:" + s.record().id()));
    }
    assertEquals(3, scriptButtons(data));
    assertTrue(data.contains("bp:x"));
    assertFalse(data.stream().anyMatch(d -> d.startsWith("bp:l:")), "no pager for a single page");
  }

  @Test
  void findAliasWorks() throws Exception {
    make(1);
    assertTrue(h.say(OWNER, "/find"));
    assertTrue(h.lastSent().getText().contains("1 шт."));
  }

  @Test
  void pagesOfEightWithNavigation() throws Exception {
    make(10);
    h.say(OWNER, "/list");
    List<String> first = CommandHarness.callbackData(h.lastSent().getReplyMarkup());
    assertEquals(8, scriptButtons(first));
    assertTrue(CommandHarness.labels(h.lastSent().getReplyMarkup()).contains("1 / 2"));
    assertTrue(CommandHarness.labels(h.lastSent().getReplyMarkup()).contains("›"));
    assertTrue(first.contains("bp:l:1"));

    h.press(OWNER, FIRST_ID, "bp:l:1");
    var page2 = h.lastEdit();
    assertEquals(FIRST_ID, page2.getMessageId());
    assertEquals(2, scriptButtons(CommandHarness.callbackData(page2.getReplyMarkup())));
    List<String> labels = CommandHarness.labels(page2.getReplyMarkup());
    assertTrue(labels.contains("2 / 2"));
    assertTrue(labels.contains("‹"));
    assertTrue(CommandHarness.callbackData(page2.getReplyMarkup()).contains("bp:l:0"));

    h.press(OWNER, FIRST_ID, "bp:l:0");
    assertEquals(8, scriptButtons(CommandHarness.callbackData(h.lastEdit().getReplyMarkup())));
  }

  @Test
  void pageIndexIsClamped() throws Exception {
    make(10);
    h.press(OWNER, FIRST_ID, "bp:l:99");
    assertTrue(CommandHarness.labels(h.lastEdit().getReplyMarkup()).contains("2 / 2"));
    h.press(OWNER, FIRST_ID, "bp:l:-5");
    assertTrue(CommandHarness.labels(h.lastEdit().getReplyMarkup()).contains("1 / 2"));
    h.press(OWNER, FIRST_ID, "bp:l:abc");
    assertTrue(CommandHarness.labels(h.lastEdit().getReplyMarkup()).contains("1 / 2"));
  }

  @Test
  void fullViewShowsCompleteDescriptionAndCode() throws Exception {
    h.create("script().when(message.text.cic(\"tiktok.com/very/long/path/that/is/cut\"))"
        + ".then(message.reply(\"ok\"))", OWNER, null);
    h.say(OWNER, "/list");
    assertTrue(CommandHarness.labels(h.lastSent().getReplyMarkup()).contains("📖 Полностью"));
    h.press(OWNER, FIRST_ID, "bp:v");
    String text = h.lastEdit().getText();
    assertTrue(text.contains("<pre>script().when(message.text.cic"), text);
    assertTrue(text.contains("содержит"), text);
    assertTrue(CommandHarness.labels(h.lastEdit().getReplyMarkup()).contains("📋 Кратко"));
    // paging keeps the mode
    h.press(OWNER, FIRST_ID, "bp:l:0");
    assertTrue(h.lastEdit().getText().contains("<pre>"));
    h.press(OWNER, FIRST_ID, "bp:v");
    assertTrue(!h.lastEdit().getText().contains("<pre>"));
  }

  @Test
  void queryFiltersAndSticksToTheListMessage() throws Exception {
    make(3);
    LoadedScript target = h.create("script().when(message.text.eq(\"banana\")).then(nothing())",
        OWNER, null);
    h.say(OWNER, "/list banana");
    SendMessage m = h.lastSent();
    assertTrue(m.getText().contains("🔎 «banana»: 1 найдено"), m.getText());
    List<String> data = CommandHarness.callbackData(m.getReplyMarkup());
    assertEquals(List.of("bp:s:" + target.record().id(), "bp:v", "bp:x"), data);

    // pager callbacks of that message keep the filter
    h.press(OWNER, FIRST_ID, "bp:l:0");
    assertTrue(h.lastEdit().getText().contains("banana"));
    assertEquals(1, scriptButtons(CommandHarness.callbackData(h.lastEdit().getReplyMarkup())));
  }

  @Test
  void queryMatchesIdCaseInsensitivelyAndNothingFound() throws Exception {
    LoadedScript s = h.create(CommandHarness.groovy("zzz"), OWNER, null);
    h.say(OWNER, "/list " + s.record().id().toUpperCase());
    assertTrue(h.lastSent().getText().contains("1 найдено"));
    h.say(OWNER, "/list qqqqq");
    assertTrue(h.lastSent().getText().contains("Ничего не найдено"));
  }

  @Test
  void listShowsDisabledAndBrokenCounters() throws Exception {
    List<LoadedScript> scripts = make(2);
    h.runtime.setEnabled(scripts.get(0).record().id(), false);
    h.say(OWNER, "/list");
    assertTrue(h.lastSent().getText().contains("⏸ выключено: 1"), h.lastSent().getText());
    assertTrue(CommandHarness.labels(h.lastSent().getReplyMarkup()).stream()
        .anyMatch(l -> l.startsWith("⏸")));
  }

  // ------------------------------------------------------------- card / toggle / delete

  @Test
  void openingCardFromList() throws Exception {
    LoadedScript s = make(1).get(0);
    h.press(OWNER, FIRST_ID, "bp:s:" + s.record().id());
    var edit = h.lastEdit();
    assertTrue(edit.getText().startsWith("📜 #" + s.record().id()));
    assertTrue(CommandHarness.callbackData(edit.getReplyMarkup()).contains("bp:l:0"));
  }

  @Test
  void unknownScriptOrOtherChatScript() throws Exception {
    h.press(OWNER, FIRST_ID, "bp:s:nope");
    assertTrue(h.answerTexts().contains("Скрипт не найден (уже удалён?)"));
    LoadedScript other = h.runtime.create("-777", "groovy", NOTHING_SRC, 1, null, null, "chat");
    h.press(OWNER, FIRST_ID, "bp:t:" + other.record().id());
    assertTrue(h.runtime.find(other.record().id()).orElseThrow().record().enabled());
  }

  static final String NOTHING_SRC = "script().when(any()).then(nothing())";

  @Test
  void ownerTogglesEnabled() throws Exception {
    LoadedScript s = make(1).get(0);
    h.press(OWNER, FIRST_ID, "bp:t:" + s.record().id());
    assertFalse(h.runtime.find(s.record().id()).orElseThrow().record().enabled());
    assertTrue(h.answerTexts().contains("Выключен"));
    assertTrue(h.lastEdit().getText().contains("выключен"));
    assertTrue(CommandHarness.labels(h.lastEdit().getReplyMarkup()).contains("▶️ Включить"));

    h.press(OWNER, FIRST_ID, "bp:t:" + s.record().id());
    assertTrue(h.runtime.find(s.record().id()).orElseThrow().record().enabled());
    assertTrue(h.answerTexts().contains("Включён"));
  }

  @Test
  void toggleDeniedForStrangerButAllowedForAdmin() throws Exception {
    LoadedScript s = make(1).get(0);
    h.press(STRANGER, FIRST_ID, "bp:t:" + s.record().id());
    assertTrue(h.runtime.find(s.record().id()).orElseThrow().record().enabled());
    assertTrue(h.answerTexts().stream().anyMatch(t -> t.startsWith("Недостаточно прав")));
    assertTrue(h.answers().stream().anyMatch(a -> Boolean.TRUE.equals(a.getShowAlert())));
    assertTrue(h.edits().isEmpty());

    h.press(ADMIN, FIRST_ID, "bp:t:" + s.record().id());
    assertFalse(h.runtime.find(s.record().id()).orElseThrow().record().enabled());
  }

  @Test
  void legacyScriptWithoutOwnerBelongsToChatAdmins() throws Exception {
    LoadedScript s = h.create(NOTHING_SRC, 0, null);
    h.press(STRANGER, FIRST_ID, "bp:t:" + s.record().id());
    assertTrue(h.runtime.find(s.record().id()).orElseThrow().record().enabled());
  }

  @Test
  void deleteNeedsConfirmation() throws Exception {
    LoadedScript s = make(1).get(0);
    String id = s.record().id();
    h.press(OWNER, FIRST_ID, "bp:d:" + id);
    assertTrue(h.lastEdit().getText().contains("Удалить скрипт"));
    assertEquals(List.of("bp:D:" + id, "bp:s:" + id),
        CommandHarness.callbackData(h.lastEdit().getReplyMarkup()));
    assertTrue(h.runtime.find(id).isPresent());

    h.press(OWNER, FIRST_ID, "bp:D:" + id);
    assertTrue(h.runtime.find(id).isEmpty());
    assertTrue(h.runtime.list(CHAT).isEmpty());
    assertTrue(h.answerTexts().contains("Скрипт удалён"));
    assertTrue(h.lastSent().getText().contains("удалён"));
    assertTrue(h.lastSent().getText().contains("#" + id));
    assertTrue(h.lastEdit().getText().contains("Скрипты чата"));
  }

  @Test
  void deleteDeniedForStranger() throws Exception {
    LoadedScript s = make(1).get(0);
    String id = s.record().id();
    h.press(STRANGER, FIRST_ID, "bp:d:" + id);
    h.press(STRANGER, FIRST_ID, "bp:D:" + id);
    assertTrue(h.runtime.find(id).isPresent());
    assertEquals(2, h.answerTexts().stream().filter(t -> t.startsWith("Недостаточно прав")).count());
    assertTrue(h.edits().isEmpty());
  }

  @Test
  void adminMayDelete() throws Exception {
    LoadedScript s = make(1).get(0);
    h.press(ADMIN, FIRST_ID, "bp:D:" + s.record().id());
    assertTrue(h.runtime.list(CHAT).isEmpty());
  }

  @Test
  void closeButtonDeletesTheMessage() {
    h.press(STRANGER, 555, "bp:x");
    assertEquals(1, h.deletes().size());
    assertEquals(555, h.deletes().get(0).getMessageId());
    assertEquals(CHAT, h.deletes().get(0).getChatId());
  }

  // ------------------------------------------------------------- features

  @Test
  void featureGroupsAreListedAsOneButton() throws Exception {
    h.create(CommandHarness.groovy("w1"), OWNER, "weather");
    h.create(CommandHarness.groovy("w2"), OWNER, "weather");
    h.create(CommandHarness.groovy("j1"), OWNER, "jokes");
    h.create(CommandHarness.groovy("plain"), OWNER, null);
    h.say(OWNER, "/list");
    List<String> labels = CommandHarness.labels(h.lastSent().getReplyMarkup());
    List<String> data = CommandHarness.callbackData(h.lastSent().getReplyMarkup());
    assertTrue(labels.contains("📦 weather (2)"), labels.toString());
    assertTrue(labels.contains("📦 jokes (1)"));
    assertTrue(data.contains("bp:f:" + ScriptListUi.featureHash("weather")));
    assertEquals(1, scriptButtons(data));
  }

  @Test
  void featureViewListsItsScriptsAndOffersDelete() throws Exception {
    LoadedScript a = h.create(CommandHarness.groovy("w1"), OWNER, "weather");
    h.create(CommandHarness.groovy("w2"), OWNER, "weather");
    h.create(CommandHarness.groovy("j1"), OWNER, "jokes");
    String hash = ScriptListUi.featureHash("weather");
    h.press(OWNER, FIRST_ID, "bp:f:" + hash);
    var edit = h.lastEdit();
    assertTrue(edit.getText().contains("weather"));
    List<String> data = CommandHarness.callbackData(edit.getReplyMarkup());
    assertEquals(2, scriptButtons(data));
    assertTrue(data.contains("bp:s:" + a.record().id()));
    assertTrue(data.contains("bp:F:" + hash));
    assertTrue(data.contains("bp:l:0"));
  }

  @Test
  void unknownFeatureHashFallsBackToList() throws Exception {
    make(1);
    h.press(OWNER, FIRST_ID, "bp:f:deadbeef");
    assertTrue(h.lastEdit().getText().contains("Скрипты чата"));
  }

  @Test
  void deleteFeatureWithConfirmation() throws Exception {
    h.create(CommandHarness.groovy("w1"), OWNER, "weather");
    h.create(CommandHarness.groovy("w2"), OWNER, "weather");
    LoadedScript keep = h.create(CommandHarness.groovy("j1"), OWNER, "jokes");
    String hash = ScriptListUi.featureHash("weather");

    h.press(OWNER, FIRST_ID, "bp:F:" + hash);
    assertTrue(h.lastEdit().getText().contains("Удалить фичу"));
    assertTrue(h.lastEdit().getText().contains("(2)"));
    assertEquals(List.of("bp:G:" + hash, "bp:f:" + hash),
        CommandHarness.callbackData(h.lastEdit().getReplyMarkup()));
    assertEquals(3, h.runtime.list(CHAT).size());

    h.press(OWNER, FIRST_ID, "bp:G:" + hash);
    assertEquals(1, h.runtime.list(CHAT).size());
    assertTrue(h.runtime.find(keep.record().id()).isPresent());
    assertTrue(h.lastEdit().getText().contains("удалена (2 скр.)"), h.lastEdit().getText());
  }

  @Test
  void deleteFeatureDeniedWhenAnyScriptIsNotYours() throws Exception {
    h.create(CommandHarness.groovy("w1"), OWNER, "weather");
    h.create(CommandHarness.groovy("w2"), STRANGER, "weather");
    String hash = ScriptListUi.featureHash("weather");
    h.press(STRANGER, FIRST_ID, "bp:F:" + hash);
    h.press(STRANGER, FIRST_ID, "bp:G:" + hash);
    assertEquals(2, h.runtime.list(CHAT).size());
    assertEquals(2, h.answerTexts().stream().filter(t -> t.startsWith("Недостаточно прав")).count());

    h.press(ADMIN, FIRST_ID, "bp:G:" + hash);
    assertTrue(h.runtime.list(CHAT).isEmpty());
  }

  @Test
  void deleteUnknownFeature() {
    h.press(OWNER, FIRST_ID, "bp:G:cafe");
    assertTrue(h.answerTexts().contains("Фича не найдена"));
  }

  // ------------------------------------------------------------- stale buttons

  @Test
  void unknownCallbackSaysButtonIsStale() {
    h.press(OWNER, FIRST_ID, "bp:zzz");
    assertEquals(List.of("Кнопка устарела"), h.answerTexts());
    h.press(OWNER, FIRST_ID, "bp:");
    assertTrue(h.answerTexts().stream().filter("Кнопка устарела"::equals).count() >= 2);
  }

  @Test
  void unknownScriptAction() throws Exception {
    // "c" and "e" are handled; an id for a registered-but-unsupported action cannot occur from
    // the UI, so just make sure a known action with a missing script never throws
    h.press(OWNER, FIRST_ID, "bp:c:missing");
    h.press(OWNER, FIRST_ID, "bp:e:missing");
    assertEquals(2, h.answerTexts().stream().filter(t -> t.startsWith("Скрипт не найден")).count());
  }
}
