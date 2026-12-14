package ru.holyway.botplatform.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import ru.holyway.botplatform.scripting.ExamplesCatalog;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngine;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngineTest;

import java.time.Duration;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The REST and sticker examples from the editor gallery, run like the AI agent checks its own
 * features: on a fake chat with mocked HTTP.
 */
class ExamplesBehaviourTest {

  static final JsScriptEngine ENGINE = new JsScriptEngine(
      JsScriptEngineTest.properties(Duration.ofSeconds(5), 2_000_000));
  static final ObjectMapper JSON = new ObjectMapper();

  @AfterAll
  static void close() {
    ENGINE.close();
  }

  static final String MSG = "{\"type\":\"message\",\"text\":%s,\"from\":{\"id\":1,\"first_name\":\"Аня\"}}";

  static String message(String text) {
    try {
      return MSG.formatted(JSON.writeValueAsString(text));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  /** example id → tests in the agent's format. */
  static final Map<String, String> TESTS = Map.of(
      "rest-weather", "[{\"name\":\"ok\",\"event\":" + message("/weather Алматы") + ","
          + "\"http\":[{\"url_contains\":\"wttr.in/%D0%90\",\"status\":200,\"body\":"
          + "\"{\\\"current_condition\\\":[{\\\"temp_C\\\":\\\"-3\\\",\\\"FeelsLikeC\\\":\\\"-7\\\","
          + "\\\"windspeedKmph\\\":\\\"11\\\",\\\"lang_ru\\\":[{\\\"value\\\":\\\"Снег\\\"}],"
          + "\\\"weatherDesc\\\":[{\\\"value\\\":\\\"Snow\\\"}]}]}\"}],"
          + "\"expect\":{\"actions\":[{\"type\":\"send\",\"text_contains\":\"Алматы: -3°C\"}]}},"
          + "{\"name\":\"down\",\"event\":" + message("/weather") + ",\"http\":[{\"url_contains\":"
          + "\"wttr.in\",\"status\":503,\"body\":\"x\"}],\"expect\":{\"actions\":[{\"type\":\"send\","
          + "\"text_contains\":\"503\"}]}}]",
      "rest-github", "[{\"name\":\"404\",\"event\":" + message("/gh nobody") + ","
          + "\"http\":[{\"url_contains\":\"api.github.com/users/nobody\",\"status\":404,\"body\":\"{}\"}],"
          + "\"expect\":{\"actions\":[{\"type\":\"send\",\"text_contains\":\"Нет такого\"}]}},"
          + "{\"name\":\"ok\",\"event\":" + message("/gh octo") + ",\"http\":[{\"url_contains\":"
          + "\"api.github.com\",\"status\":200,\"body\":\"{\\\"login\\\":\\\"octo\\\",\\\"public_repos\\\":8,"
          + "\\\"followers\\\":5,\\\"html_url\\\":\\\"https://github.com/octo\\\"}\"}],"
          + "\"expect\":{\"actions\":[{\"type\":\"send\",\"text_contains\":\"репозиториев: 8\"}]}}]",
      "rest-crypto-cache", "[{\"name\":\"ok\",\"event\":" + message("/btc") + ",\"http\":[{"
          + "\"url_contains\":\"coingecko\",\"status\":200,\"body\":\"{\\\"bitcoin\\\":{\\\"usd\\\":1},"
          + "\\\"ethereum\\\":{\\\"usd\\\":2},\\\"the-open-network\\\":{\\\"usd\\\":3}}\"}],"
          + "\"expect\":{\"actions\":[{\"type\":\"send\",\"text_contains\":\"TON $3\"}]}},"
          + "{\"name\":\"down\",\"event\":" + message("/crypto") + ",\"http\":[{\"url_contains\":"
          + "\"coingecko\",\"status\":429,\"body\":\"\"}],\"expect\":{\"actions\":[{\"type\":\"send\","
          + "\"text_contains\":\"недоступны\"}]}}]",
      "rest-llm-post", "[{\"name\":\"no key\",\"event\":" + message("/ask hi") + ","
          + "\"expect\":{\"actions\":[{\"type\":\"send\",\"text_contains\":\"LLM_KEY\"}]}}]",
      "rest-webhook", "[{\"name\":\"no hook\",\"event\":" + message("#идея бот") + ","
          + "\"expect\":{\"actions\":[{\"type\":\"send\",\"text_contains\":\"IDEAS_WEBHOOK\"}]}}]",
      "rest-price-tracker", "[{\"name\":\"watch\",\"event\":" + message("https://shop.example/p/1")
          + ",\"http\":[{\"url_contains\":\"shop.example\",\"status\":200,\"body\":"
          + "\"<html><head><meta property=\\\"product:price:amount\\\" content=\\\"1 990\\\"></head></html>\"}],"
          + "\"expect\":{\"actions\":[{\"type\":\"send\",\"text_contains\":\"Сейчас: 1990\"}]}}]",
      "rest-daily-digest", "[{\"name\":\"9am\",\"event\":{\"type\":\"schedule\",\"index\":0},"
          + "\"http\":[{\"url_contains\":\"er-api\",\"status\":200,\"body\":\"{\\\"rates\\\":{\\\"RUB\\\":90}}\"},"
          + "{\"url_contains\":\"wttr.in\",\"status\":200,\"body\":\"+1°C Ясно\"}],"
          + "\"expect\":{\"actions\":[{\"type\":\"send\",\"text_contains\":\"90.00\"}]}}]",
      "sticker-keyword", "[{\"name\":\"cat\",\"event\":" + message("смотри какой котик") + ","
          + "\"expect\":{\"actions\":[{\"type\":\"sticker_from_set\",\"text_contains\":\"HotCherry\"}]}},"
          + "{\"name\":\"no\",\"event\":" + message("котлеты") + ",\"expect\":{\"handled\":false}}]",
      "sticker-echo-pack", "[{\"name\":\"no set\",\"event\":{\"type\":\"sticker\",\"sticker\":"
          + "{\"file_id\":\"x\",\"emoji\":\"😀\"},\"from\":{\"id\":1,\"first_name\":\"Аня\"}},"
          + "\"expect\":{\"no_actions\":true}}]");

  @TestFactory
  Stream<DynamicTest> examplesWork() {
    ExamplesCatalog catalog = new ExamplesCatalog();
    AiAgentService agent = new AiAgentService(null, ENGINE, null, null, null, null, null, null,
        JsScriptEngineTest.properties(Duration.ofSeconds(5), 2_000_000));
    return TESTS.entrySet().stream().sorted(Map.Entry.comparingByKey())
        .map(entry -> DynamicTest.dynamicTest(entry.getKey(), () -> {
          ExamplesCatalog.Example example = catalog.all().stream()
              .filter(e -> e.id().equals(entry.getKey())).findFirst().orElseThrow();
          ObjectNode answer = JSON.createObjectNode().put("feature", example.title())
              .put("summary", example.description());
          ArrayNode scripts = answer.putArray("scripts");
          scripts.addObject().put("name", example.title()).put("code", example.source());
          answer.set("tests", JSON.readTree(entry.getValue()));
          AiAgentService.Attempt attempt = agent.verify("-100777", 42,
              JSON.writeValueAsString(answer));
          String report = AiAgentService.feedback(attempt);
          assertTrue(attempt.ok(), report);
        }));
  }
}
