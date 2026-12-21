package ru.holyway.botplatform.ai;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.telegram.telegrambots.meta.api.methods.commands.SetMyCommands;
import org.telegram.telegrambots.meta.api.methods.send.SendDocument;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.bots.AbsSender;
import ru.holyway.botplatform.command.CommandRouter;
import ru.holyway.botplatform.command.ScriptViews;
import ru.holyway.botplatform.runtime.PermissionService;
import ru.holyway.botplatform.runtime.RuntimeTestSupport;
import ru.holyway.botplatform.scripting.engine.groovy.GroovyDslEngine;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngine;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngineTest;
import ru.holyway.botplatform.storage.memory.MemoryAiRequestStore;
import ru.holyway.botplatform.telegram.TelegramMessageEntity;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static ru.holyway.botplatform.runtime.RuntimeTestSupport.CHAT;
import static ru.holyway.botplatform.runtime.RuntimeTestSupport.message;

class AiMaxCommandTest {
  private static final JsScriptEngine JS = new JsScriptEngine(
      JsScriptEngineTest.properties(Duration.ofSeconds(5), 2_000_000));
  private final AbsSender sender = mock(AbsSender.class);

  @AfterAll
  static void close() {
    JS.close();
  }

  @Test
  void hiddenAndSilentEvenForChatAdminsOutsideBotAdmins() throws Exception {
    var agent = mock(AiAgentService.class);
    var client = mock(LlmClient.class);
    var permissions = mock(PermissionService.class);
    when(permissions.isChatAdmin(CHAT, 99)).thenReturn(true);
    var router = new CommandRouter("bot").register(new AiMaxCommand(permissions, client, agent));
    assertFalse(router.describe().contains("aimax"));
    assertTrue(router.handleMessage(new TelegramMessageEntity(
        message("/aimax@bot test", 99, 1), null, sender)));
    verifyNoInteractions(agent, client, sender);
    router.publishMenu(sender);
    verify(sender).execute(argThat((SetMyCommands menu) -> menu.getCommands().isEmpty()));
  }

  private static String answer(int length) {
    String code = "on.command('ping', m => m.reply('pong'))";
    String padding = "/*😀" + "я".repeat(length - 5 - code.length()) + "*/";
    return AiAgentWebTest.FIXED.replace("on.command", padding + "on.command");
  }

  @ParameterizedTest
  @CsvSource({"aimax,4096,false", "aimax,4097,true", "aimax,25000,true", "ai,4097,false"})
  void selectsClientAndAttachesOnlyOversizedMaxScripts(String command, int length,
                                                       boolean attach) throws Exception {
    var f = new RuntimeTestSupport.Fixture(new GroovyDslEngine(), JS, 100, 20000);
    var permissions = f.permissions;
    when(permissions.isBotAdmin(42)).thenReturn(true);
    var views = new ScriptViews(f.statsStore, f.stats, permissions, f.properties, f.runtime);
    var regular = new AiAgentWebTest.FakeLlm(answer(length));
    var max = new AiAgentWebTest.FakeLlm(answer(60001), answer(length));
    var agent = new AiAgentService(regular, JS, f.runtime, new MemoryAiRequestStore(), null,
        permissions, f.stats, views, f.properties);
    try {
      var router = new CommandRouter("bot").register(agent)
          .register(new AiMaxCommand(permissions, max, agent));
      var input = message("/" + command + " test", 42, 1);
      input.setReplyToMessage(message("reply context", 42, 2));
      assertTrue(router.handleMessage(new TelegramMessageEntity(input, null, sender)));
      verify(sender, timeout(15000)).execute(argThat((SendMessage m) ->
          m.getText().contains("установлена")));
      boolean isMax = command.equals("aimax");
      assertEquals(isMax ? 2 : 0, max.calls.size());
      assertEquals(isMax ? 0 : 1, regular.calls.size());
      if (isMax) {
        assertTrue(max.calls.getLast().getLast().content().contains("60000"));
        assertTrue(max.calls.getFirst().getFirst().content().contains("60000"));
        assertTrue(max.calls.getFirst().getFirst().content().contains("reply context"));
      }
      String source = f.runtime.list(CHAT).getFirst().record().source();
      assertEquals(length, source.codePointCount(0, source.length()));
      if (attach) {
        var file = ArgumentCaptor.forClass(SendDocument.class);
        verify(sender, timeout(3000)).execute(file.capture());
        var document = file.getValue().getDocument();
        assertTrue(document.getMediaName().endsWith(".js"));
        assertEquals(source, new String(document.getNewMediaStream().readAllBytes(),
            StandardCharsets.UTF_8));
      } else {
        verify(sender, after(100).never()).execute(any(SendDocument.class));
      }
    } finally {
      agent.shutdown();
    }
  }
}
