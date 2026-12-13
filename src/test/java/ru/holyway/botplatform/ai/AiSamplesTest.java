package ru.holyway.botplatform.ai;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngine;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngineTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real LLM answers (generated with the production system prompt) replayed through the same
 * verification the agent runs before installing a feature: parse, compile, run the tests.
 * Add a file to src/test/resources/ai/samples to pin a scenario.
 */
class AiSamplesTest {

  static final JsScriptEngine ENGINE = new JsScriptEngine(
      JsScriptEngineTest.properties(Duration.ofSeconds(5), 2_000_000));

  @AfterAll
  static void close() {
    ENGINE.close();
  }

  static AiAgentService agent() {
    return new AiAgentService(null, ENGINE, null, null, null, null, null, null,
        JsScriptEngineTest.properties(Duration.ofSeconds(5), 2_000_000));
  }

  @TestFactory
  Stream<DynamicTest> samplesPassVerification() throws IOException {
    AiAgentService agent = agent();
    Path dir = Path.of("src/test/resources/ai/samples");
    return Files.list(dir).filter(p -> p.toString().endsWith(".json")).sorted()
        .map(path -> DynamicTest.dynamicTest(path.getFileName().toString(), () -> {
          String answer = Files.readString(path, StandardCharsets.UTF_8);
          AiAgentService.Attempt attempt = agent.verify("-100777", 42, answer);
          String report = AiAgentService.feedback(attempt);
          System.out.println("=== " + path.getFileName() + " ok=" + attempt.ok() + "\n" + report);
          assertTrue(attempt.ok(), report);
        }));
  }
}
