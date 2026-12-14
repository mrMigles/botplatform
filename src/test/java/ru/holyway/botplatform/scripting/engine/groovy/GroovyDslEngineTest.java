package ru.holyway.botplatform.scripting.engine.groovy;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import ru.holyway.botplatform.scripting.Script;
import ru.holyway.botplatform.scripting.engine.ScriptCompileException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class GroovyDslEngineTest {

  private final GroovyDslEngine engine = new GroovyDslEngine();

  static List<String> corpus(String name) throws IOException {
    try (InputStream in = GroovyDslEngineTest.class.getResourceAsStream("/" + name)) {
      return Arrays.stream(new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n"))
          .map(String::strip).filter(s -> !s.isEmpty()).toList();
    }
  }

  @AfterEach
  void cleanUp() {
    System.clearProperty("botplatform.pwned");
  }

  /** Real scripts (old inline catalog, docs, tests) must keep working under the new validator. */
  @TestFactory
  Stream<DynamicTest> legacyScriptsCompileStrictly() throws IOException {
    return corpus("v1-compat-scripts.txt").stream().map(source -> DynamicTest.dynamicTest(
        source.length() > 80 ? source.substring(0, 80) : source, () -> {
          Script lenient = engine.compileScript(source, 7, false);
          assertNotNull(lenient, "corpus entry must be valid for the legacy validator");
          Script strict = engine.compileScript(source, 7, true);
          assertNotNull(strict);
          assertEquals(7, strict.getOwner());
          assertEquals(source, strict.getStringScript());
        }));
  }

  @Test
  void pureJdkHelpersOfTheOldBlacklistStillCompile() {
    assertDoesNotThrow(() -> engine.compileScript("script().when(any()).then(message.send("
        + "text(\"n\").add(String.format('%d %d %s %d', Math.abs(-5), Math.max(1, 2), "
        + "Math.floor(2.5), \"7\".toInteger()))))", 1, true));
  }

  @Test
  void expensiveOperationsStayAvailableOnScriptValues() {
    for (String source : List.of(
        "script().when(message.text.eq(number(5).multiply(3))).then(nothing())",
        "script().when(message.text.eq(text(\"abc\").replaceAll(\"b\", \"x\"))).then(nothing())",
        "script().when(message.text.matches(\"a.*\")).then(nothing())",
        "script().when(any()).then(message.send(text(String.format(\"%.2f руб\", 5.0))))",
        "script().when(any()).then(message.send(text(String.format(\"%5s|\", \"x\"))))")) {
      assertDoesNotThrow(() -> engine.compileScript(source, 1, true), source);
    }
  }

  @TestFactory
  Stream<DynamicTest> attacksAreRejected() throws IOException {
    return corpus("v1-attack-scripts.txt").stream().map(source -> DynamicTest.dynamicTest(
        source.length() > 80 ? source.substring(0, 80) : source, () -> {
          assertThrows(ScriptCompileException.class,
              () -> engine.compileScript(source, 1, true));
          assertNull(System.getProperty("botplatform.pwned"), "payload was executed");
        }));
  }

  @Test
  void legacyValidatorWasBypassable() {
    // documents the vulnerability fixed by the allow-list: the old rules let this through
    assertDoesNotThrow(() -> engine.compileScript("script().when(any()).then(sout(message.class."
        + "classLoader.loadClass('java.lang.System').setProperty('botplatform.pwned','1')))", 1,
        false));
    assertEquals("1", System.getProperty("botplatform.pwned"));
  }

  @Test
  void bindingCanNotBePoisonedForNextCompilation() throws Exception {
    // reassigning a binding variable is harmless now: every compilation gets a fresh binding
    engine.compileScript("script().when(any()).then(nothing()); message = null", 1, true);
    engine.compileScript("script().when(any()).then(nothing()); message = null", 1, false);
    Script next = engine.compileScript("script().when(message.text.eq(\"x\")).then(nothing())", 1,
        true);
    assertNotNull(next.getPredicates());
  }

  @Test
  void dollarSignIsLiteral() throws Exception {
    Script script = engine.compileScript("script().when(message.text.eq(\"$5\")).then(nothing())",
        1, true);
    assertEquals("script().when(message.text.eq(\"$5\")).then(nothing())", script.getStringScript());
  }

  @Test
  void nonScriptResultIsRejected() {
    ScriptCompileException e = assertThrows(ScriptCompileException.class,
        () -> engine.compileScript("text(\"x\")", 1, true));
    assertTrue(e.getMessage().contains("script()"));
  }

  @Test
  void syntaxErrorsAreReadable() {
    ScriptCompileException e = assertThrows(ScriptCompileException.class,
        () -> engine.compileScript("script().when(", 1, true));
    assertFalse(e.getMessage().isBlank());
  }

  @Test
  void violationMessageIsHumanReadable() {
    ScriptCompileException e = assertThrows(ScriptCompileException.class,
        () -> engine.compileScript("script().when(any()).then(sout(\"x\".execute()))", 1, true));
    assertTrue(e.getMessage().contains("execute"), e.getMessage());
  }
}
