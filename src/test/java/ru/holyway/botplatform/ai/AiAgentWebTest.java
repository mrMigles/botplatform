package ru.holyway.botplatform.ai;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import ru.holyway.botplatform.config.BotProperties;
import ru.holyway.botplatform.runtime.PermissionService;
import ru.holyway.botplatform.runtime.RuntimeTestSupport;
import ru.holyway.botplatform.scripting.engine.groovy.GroovyDslEngine;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngine;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngineTest;
import ru.holyway.botplatform.storage.AiRequest;
import ru.holyway.botplatform.storage.memory.MemoryAiRequestStore;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** The agent loop and the web entry point with a scripted fake model. */
class AiAgentWebTest {

  static final JsScriptEngine JS = new JsScriptEngine(
      JsScriptEngineTest.properties(Duration.ofSeconds(5), 2_000_000));

  static final String BROKEN = "{\"feature\":\"Пинг\",\"summary\":\"/ping\",\"scripts\":[{\"name\":\"ping\","
      + "\"code\":\"on.command('ping', m => m.reply('pang'))\"}],\"tests\":[{\"name\":\"ping\","
      + "\"event\":{\"type\":\"message\",\"text\":\"/ping\"},\"expect\":{\"actions\":[{\"type\":\"send\",\"text_contains\":\"pong\"}]}}]}";
  static final String FIXED = BROKEN.replace("'pang'", "'pong'");

  @AfterAll
  static void close() {
    JS.close();
  }

  static final class FakeLlm implements LlmClient {
    final List<String> answers;
    final List<List<Turn>> calls = new ArrayList<>();

    FakeLlm(String... answers) {
      this.answers = new ArrayList<>(List.of(answers));
    }

    @Override
    public String complete(String system, List<Turn> conversation) {
      calls.add(List.copyOf(conversation));
      return answers.size() > 1 ? answers.remove(0) : answers.get(0);
    }

    @Override
    public String describe() {
      return "fake";
    }
  }

  AiAgentService agent(LlmClient llm, MemoryAiRequestStore store) {
    RuntimeTestSupport.Fixture f = new RuntimeTestSupport.Fixture(new GroovyDslEngine(), JS, 100,
        20000);
    BotProperties p = f.properties;
    return new AiAgentService(llm, JS, f.runtime, store, null, mock(PermissionService.class),
        f.stats, null, p);
  }

  @Test
  void catalogDescriptionUsesSharedQuotaAndFallsBackOnProviderFailure() {
    FakeLlm llm = new FakeLlm("Отвечает на команду /ping");
    AiAgentService agent = agent(llm, new MemoryAiRequestStore());
    assertEquals("Отвечает на команду /ping", agent.catalogDescription("-100", 5, "code"));
    assertEquals("code", llm.calls.getFirst().getFirst().content());
    assertNull(agent.catalogDescription("-100", 5, "code"));
    assertEquals(1, llm.calls.size());
    assertNull(agent(new FakeLlm(), new MemoryAiRequestStore())
        .catalogDescription("-100", 6, "code"));
  }

  @Test
  void loopFeedsTestFailuresBackUntilItPasses() throws Exception {
    FakeLlm llm = new FakeLlm(BROKEN, FIXED);
    AiAgentService agent = agent(llm, new MemoryAiRequestStore());
    AiAgentService.Generation g = agent.generate("-100", 1, "make /ping", s -> { });
    assertTrue(g.ok());
    assertEquals(2, g.iterations());
    String feedback = llm.calls.get(1).get(2).content();
    assertTrue(feedback.contains("[FAIL] ping"), feedback);
  }

  @Test
  void webFixSendsSourceAndProblemAndIsThrottled() throws Exception {
    FakeLlm llm = new FakeLlm(FIXED);
    MemoryAiRequestStore store = new MemoryAiRequestStore();
    AiAgentService agent = agent(llm, store);
    AiAgentService.Generation g = agent.generateForWeb("-100", "Чат", 5, "Вася", "fix", "",
        "js", "on.command('ping', m => m.reply('pang'))", "reply should be pong");
    assertTrue(g.ok());
    String turn = llm.calls.get(0).get(0).content();
    assertTrue(turn.contains("m.reply('pang')") && turn.contains("reply should be pong"), turn);
    assertEquals(AiRequest.DONE, store.since(java.time.Instant.EPOCH).get(0).status());
    AiAgentService.Refused refused = assertThrows(AiAgentService.Refused.class,
        () -> agent.generateForWeb("-100", "Чат", 5, "Вася", "new", "ещё", "js", null, null));
    assertTrue(refused.getMessage().contains("мин"), refused.getMessage());
    // auto-fix right after is allowed: only the daily chat limit applies to it
    assertTrue(agent.generateForWeb("-100", "Чат", 5, "Вася", "fix", "", "js",
        "on.command('ping', m => m.reply('pang'))", "wrong text").ok());
  }

  @Test
  void disabledAgentRefuses() {
    AiAgentService agent = agent(null, new MemoryAiRequestStore());
    assertFalse(agent.enabled());
    assertThrows(AiAgentService.Refused.class,
        () -> agent.generateForWeb("-100", "Чат", 5, "Вася", "new", "x", "js", null, null));
  }
}
