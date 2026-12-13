package ru.holyway.botplatform.runtime;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import ru.holyway.botplatform.scripting.engine.groovy.GroovyDslEngine;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngine;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngineTest;
import ru.holyway.botplatform.storage.ScriptRecord;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

/** HA: an instance picks up changes another instance made in the shared store. */
class ScriptRuntimeSyncTest {

  static final JsScriptEngine JS = new JsScriptEngine(
      JsScriptEngineTest.properties(Duration.ofSeconds(5), 2_000_000));

  @AfterAll
  static void close() {
    JS.close();
  }

  @Test
  void syncAddsUpdatesAndRemoves() {
    RuntimeTestSupport.Fixture f = new RuntimeTestSupport.Fixture(new GroovyDslEngine(), JS, 100,
        20000);
    String chat = RuntimeTestSupport.CHAT;
    Instant now = Instant.now();
    ScriptRecord stored = f.scripts.insert(new ScriptRecord(null, chat, "js",
        "on.text('a', m => m.reply('1'))", 5, null, null, true, "chat", now, now));
    f.runtime.sync();
    assertEquals(1, f.runtime.list(chat).size());
    String before = f.runtime.find(stored.id()).orElseThrow().record().source();

    f.scripts.update(stored.withSource("on.text('a', m => m.reply('2'))", now.plusSeconds(1)));
    f.runtime.sync();
    assertNotEquals(before, f.runtime.find(stored.id()).orElseThrow().record().source());

    f.scripts.update(stored.withEnabled(false, now.plusSeconds(2)));
    f.runtime.sync();
    assertFalse(f.runtime.find(stored.id()).orElseThrow().active());

    f.scripts.delete(stored.id());
    f.runtime.sync();
    assertTrue(f.runtime.list(chat).isEmpty());
  }

  @Test
  void syncKeepsUnchangedScriptsWithoutRecompiling() throws Exception {
    RuntimeTestSupport.Fixture f = new RuntimeTestSupport.Fixture(new GroovyDslEngine(), JS, 100,
        20000);
    ScriptRuntime.LoadedScript created = f.runtime.create(RuntimeTestSupport.CHAT, "js",
        "on.text('a', m => m.reply('1'))", 5, null, null, "chat");
    f.runtime.sync();
    assertSame(created, f.runtime.find(created.record().id()).orElseThrow());
  }
}
