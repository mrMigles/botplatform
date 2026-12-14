package ru.holyway.botplatform.command;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import ru.holyway.botplatform.runtime.RuntimeTestSupport;
import ru.holyway.botplatform.runtime.ScriptRuntime.LoadedScript;
import ru.holyway.botplatform.scripting.engine.groovy.GroovyDslEngine;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngine;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngineTest;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ScriptDescriberTest {

  static final JsScriptEngine JS = new JsScriptEngine(
      JsScriptEngineTest.properties(Duration.ofSeconds(5), 2_000_000));
  final RuntimeTestSupport.Fixture f = new RuntimeTestSupport.Fixture(new GroovyDslEngine(), JS,
      100, 20000);

  @AfterAll
  static void close() {
    JS.close();
  }

  LoadedScript create(String engine, String source, String name) throws Exception {
    return f.runtime.create(RuntimeTestSupport.CHAT, engine, source, 1, null, name, "chat");
  }

  @Test
  void groovyGreeting() throws Exception {
    ScriptDescriber.Description d = ScriptDescriber.describe(create("groovy",
        "script().when(message.text.eqic(\"Привет\").or(message.text.eqic(\"Хай\"))).then("
            + "message.reply(text(\"И тебе\")).andThen(message.sendSticker(\"X\")))", null));
    assertEquals(List.of("«Привет»", "«Хай»"), d.triggers());
    assertEquals("«Привет» → стикер, отвечает", d.title());
  }

  @Test
  void groovyCommandWithHttpAndCron() throws Exception {
    assertEquals("/what → отвечает, HTTP", ScriptDescriber.describe(create("groovy",
        "script().when(message.text.startWith(\"/what \")).then(message.send(request().post(\"http://x\").asJson(\"$.a\")))",
        null)).title());
    assertEquals(List.of("каждый день в 04:00"), ScriptDescriber.describe(create("groovy",
        "script().when(cron(\"0 4 * * *\")).then(message.send(\"История\"))", null)).triggers());
  }

  @Test
  void jsUsesRegistrations() throws Exception {
    ScriptDescriber.Description d = ScriptDescriber.describe(create("js", """
        on.command('quiz', m => chat.send('?', {buttons: [[{text: 'a', data: 'quiz:1'}]]}))
        on.callback('quiz:', q => q.answer('ok'))
        cron('0 9 * * *', () => chat.send('утро'))""", null));
    assertEquals(List.of("/quiz", "кнопки quiz:", "каждый день в 09:00"), d.triggers());
    assertTrue(d.title().startsWith("/quiz → "), d.title());
  }

  @Test
  void explicitNameWins() throws Exception {
    assertEquals("Викторина", ScriptDescriber.describe(create("js",
        "on.command('quiz', m => m.reply('?'))", "Викторина")).title());
  }

  @Test
  void humanizesCronAndRegex() {
    assertEquals("по будням в 10:05", ScriptDescriber.cron("5 10 * * 1-5"));
    assertEquals("каждые 15 мин", ScriptDescriber.cron("*/15 * * * *"));
    assertEquals("по расписанию 0 0 1 * *", ScriptDescriber.cron("0 0 1 * *"));
    assertEquals("…кот…", ScriptDescriber.textTrigger("/\\bкот/i"));
    assertEquals("«привет»", ScriptDescriber.textTrigger("/^привет$/i"));
    assertEquals("…привет/хай…", ScriptDescriber.textTrigger("/(привет|хай)/i"));
    assertEquals("«ok»", ScriptDescriber.textTrigger("ok"));
  }
}
