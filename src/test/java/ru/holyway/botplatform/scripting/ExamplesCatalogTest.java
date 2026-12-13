package ru.holyway.botplatform.scripting;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import ru.holyway.botplatform.scripting.engine.groovy.GroovyDslEngine;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngine;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngineTest;
import ru.holyway.botplatform.storage.ScriptRecord;

import java.time.Duration;
import java.time.Instant;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every example offered in the editor and the inline catalog must compile strictly. */
class ExamplesCatalogTest {

  static final JsScriptEngine JS = new JsScriptEngine(
      JsScriptEngineTest.properties(Duration.ofSeconds(5), 2_000_000));

  @AfterAll
  static void close() {
    JS.close();
  }

  @TestFactory
  Stream<DynamicTest> examplesCompile() {
    ExamplesCatalog catalog = new ExamplesCatalog();
    assertTrue(catalog.all().size() >= 10);
    GroovyDslEngine groovy = new GroovyDslEngine();
    return catalog.all().stream().map(e -> DynamicTest.dynamicTest(e.id(), () -> {
      ScriptRecord record = new ScriptRecord("x", "-1", e.engine(), e.source(), 1, null, null,
          true, "chat", Instant.now(), Instant.now());
      if ("js".equals(e.engine())) {
        assertDoesNotThrow(() -> JS.compile(record, true));
        assertTrue(e.chatText().startsWith("/js "));
      } else {
        assertDoesNotThrow(() -> groovy.compileScript(e.source(), 1, true));
      }
    }));
  }
}
