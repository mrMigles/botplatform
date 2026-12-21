package ru.holyway.botplatform.runtime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.scheduling.TaskScheduler;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.bots.AbsSender;
import ru.holyway.botplatform.scripting.engine.ScriptEvent;
import ru.holyway.botplatform.scripting.engine.groovy.GroovyDslEngine;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngine;
import ru.holyway.botplatform.scripting.http.ScriptHttpClient;
import ru.holyway.botplatform.stats.StatsCollector;
import ru.holyway.botplatform.storage.ScriptRecord;
import ru.holyway.botplatform.storage.memory.MemoryErrorLogStore;
import ru.holyway.botplatform.storage.memory.MemoryScriptStore;
import ru.holyway.botplatform.storage.memory.MemoryStatsStore;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static ru.holyway.botplatform.runtime.RuntimeTestSupport.CHAT;

/**
 * Drafts found in production that used DSL features which never existed (numberd, round, pow,
 * asXPath with an attribute, named sub-maps). They must now compile strictly and do what their
 * author meant.
 */
class LegacyDraftScriptsTest {

  static final GroovyDslEngine GROOVY = new GroovyDslEngine();

  ScriptHttpClient http;
  IsolatedScriptServices services;
  ScriptRuntime runtime;
  AbsSender sender;
  final AtomicReference<String> page = new AtomicReference<>();

  @BeforeEach
  void setUp() throws Exception {
    http = mock(ScriptHttpClient.class);
    when(http.execute(anyString(), anyString(), anyMap(), any())).thenAnswer(
        inv -> new ScriptHttpClient.HttpResult(200, page.get(), Map.of()));
    services = new IsolatedScriptServices(null, 50, http);
    var properties = RuntimeTestSupport.properties(100, 20000);
    runtime = new ScriptRuntime(List.of(GROOVY, mock(JsScriptEngine.class)),
        new MemoryScriptStore(), services, new StatsCollector(new MemoryStatsStore()),
        new MemoryErrorLogStore(), mock(TaskScheduler.class), properties, mock(PermissionService.class));
    sender = RuntimeTestSupport.sender();
  }

  void create(String source) throws Exception {
    runtime.create(CHAT, ScriptRecord.ENGINE_GROOVY, source, 42, null, null, "chat");
  }

  void say(String text) {
    runtime.dispatch(new ScriptEvent(ScriptEvent.Kind.MESSAGE, CHAT,
        RuntimeTestSupport.entity(text, 42, sender)));
  }

  List<String> sent() throws Exception {
    ArgumentCaptor<SendMessage> captor = ArgumentCaptor.forClass(SendMessage.class);
    verify(sender, atLeast(0)).execute(captor.capture());
    return captor.getAllValues().stream().map(SendMessage::getText).toList();
  }

  static String kaspiPage(String price) {
    StringBuilder html = new StringBuilder("<html><head>");
    for (int i = 1; i < 15; i++) {
      html.append("<meta name=\"m").append(i).append("\" content=\"x\">");
    }
    html.append("<meta property=\"product:price\" content=\"").append(price).append("\">");
    return html.append("</head><body></body></html>").toString();
  }

  @Test
  void caratCalculatorUsesFractionalMath() throws Exception {
    create("script().when(message.text.matches(\"([0-9]+)\\\\s*карат\")).then(message.send("
        + "text(\"вес: \").add(numberd(message.text.regexp(\"([0-9]+)\\\\s*карат\", 1))"
        + ".asDouble().multiply(0.2).round(100))"
        + ".add(\" сфера: \").add(numberd(message.text.regexp(\"([0-9]+)\\\\s*карат\", 1))"
        + ".multiply(0.013).pow(1/3).multiply(2).multiply(10).round(100))"
        + ".add(\" цена: \").add(number(message.text.regexp(\"([0-9]+)\\\\s*карат\", 1))"
        + ".multiply(200))))");
    say("5 карат");
    assertEquals(List.of("вес: 1.0 сфера: 8.04 цена: 1000"), sent());
  }

  @Test
  void priceTrackerStoresAndIteratesSubMap() throws Exception {
    create("script().when(message.text.startWith(\"https://kaspi.kz/shop/\")).then(var(\"price\")"
        + ".set(request().get(message.text).header(\"User-Agent\",\"insomnia/11.0.2\")"
        + ".asXPath(\"/html/head/meta[15]\", \"content\")).andThen(map.put(\"kaspi\", message.text,"
        + " var(\"price\")).andThen(message.send(text(\"Текущая цена: \").add(var(\"price\"))))))");
    // same body as the production 15m tracker, triggered by a message to test it synchronously
    create("script().when(message.text.eq(\"check\")).then(map.iterate(\"kaspi\").forEach("
        + "var(\"price\").set(request().get(item()).asXPath(\"/html/head/meta[15]\", \"content\"))"
        + ".andThen(var(\"diff\").set(number(map.get(\"kaspi\", item())).subtract(number(var(\"price\"))))"
        + ".andThen(condition(number(var(\"diff\")).gt(1000)).then(message.send(text(item())"
        + ".add(\" упала: \").add(var(\"price\"))).andThen(map.put(\"kaspi\", item(), var(\"price\"))))))))");
    create("script().when(message.text.eq(\"stop\")).then(map.put(\"kaspi\","
        + " \"https://kaspi.kz/shop/p/1\", null).andThen(message.send(\"stopped\")))");

    page.set(kaspiPage("150000"));
    say("https://kaspi.kz/shop/p/1");
    assertEquals(List.of("Текущая цена: 150000"), sent());
    assertEquals(Map.of("https://kaspi.kz/shop/p/1", "150000"),
        services.kv().get(CHAT, "kaspi"));

    page.set(kaspiPage("149500")); // a drop of 500 is below the threshold
    say("check");
    assertEquals(1, sent().size());

    page.set(kaspiPage("140 000 ₸"));
    say("check");
    assertEquals("https://kaspi.kz/shop/p/1 упала: 140 000 ₸", sent().get(1));

    say("stop");
    assertNull(services.kv().get(CHAT, "kaspi"));
  }

  @Test
  void xpathAttributeOfMissingElementIsNull() throws Exception {
    create("script().when(message.text.eq(\"go\")).then(message.send(text(\"[\")"
        + ".add(request().get(\"https://example.com\").asXPath(\"//meta[@name='nope']\", \"content\"))"
        + ".add(\"]\")))");
    page.set(kaspiPage("1"));
    say("go");
    assertEquals(1, sent().size());
  }
}
