package ru.holyway.botplatform.runtime;

import org.springframework.scheduling.TaskScheduler;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.bots.AbsSender;
import ru.holyway.botplatform.config.BotProperties;
import ru.holyway.botplatform.scripting.engine.groovy.GroovyDslEngine;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngine;
import ru.holyway.botplatform.scripting.http.ScriptHttpClient;
import ru.holyway.botplatform.stats.StatsCollector;
import ru.holyway.botplatform.storage.memory.MemoryErrorLogStore;
import ru.holyway.botplatform.storage.memory.MemoryScriptStore;
import ru.holyway.botplatform.storage.memory.MemoryStatsStore;
import ru.holyway.botplatform.telegram.TelegramMessageEntity;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Shared wiring for runtime / command tests. */
public final class RuntimeTestSupport {

  public static final String CHAT = "-100500";

  private RuntimeTestSupport() {
  }

  public static BotProperties properties(int maxPerChat, int maxSource) {
    return new BotProperties(new BotProperties.Telegram("TestBot", "t"), "memory", "", "",
        "Europe/Moscow", new BotProperties.Workers(1, 10),
        new BotProperties.Scripts(maxPerChat, maxSource, Duration.ofSeconds(5), 200_000, 100_000,
            10, new BotProperties.Http(Duration.ofSeconds(1), Duration.ofSeconds(1), 1000, false,
                java.util.List.of())),
        new BotProperties.Ha(false, "", Duration.ofSeconds(30), Duration.ofSeconds(10)),
        new BotProperties.Ai("", "", "", "openai", 3, true, 1000, Duration.ofSeconds(10),
            Duration.ofMinutes(10), 10, 2, 10,
            new BotProperties.Ai.Max("", 32000, Duration.ofMinutes(10))),
        new BotProperties.Web("http://localhost:8080", Duration.ofDays(30), Duration.ofMinutes(10), false, true));
  }

  /** Everything a runtime test needs, built around real in-memory stores. */
  public static final class Fixture {
    public final MemoryScriptStore scripts = new MemoryScriptStore();
    public final MemoryErrorLogStore errors = new MemoryErrorLogStore();
    public final MemoryStatsStore statsStore = new MemoryStatsStore();
    public final StatsCollector stats = new StatsCollector(statsStore);
    public final TaskScheduler scheduler = mock(TaskScheduler.class);
    public final BotProperties properties;
    public final ScriptRuntime runtime;
    public final PermissionService permissions = mock(PermissionService.class);

    public Fixture(GroovyDslEngine groovy, JsScriptEngine js, int maxPerChat, int maxSource) {
      this.properties = RuntimeTestSupport.properties(maxPerChat, maxSource);
      this.runtime = new ScriptRuntime(List.of(groovy, js), scripts,
          services(), stats, errors, scheduler, properties, permissions);
    }
  }

  /**
   * IsolatedScriptServices throws from http() (it is meant for a harness that supplies its own
   * HTTP executor), but the JS engine resolves services.http() on every real dispatch.
   */
  public static IsolatedScriptServices services() {
    ScriptHttpClient http = mock(ScriptHttpClient.class);
    return new IsolatedScriptServices(null, 50) {
      @Override
      public ScriptHttpClient http() {
        return http;
      }
    };
  }

  /** A sender that answers every SendMessage with a message carrying a fresh id. */
  public static AbsSender sender() {
    try {
      AbsSender sender = mock(AbsSender.class);
      AtomicInteger ids = new AtomicInteger(1000);
      when(sender.execute(any(SendMessage.class))).thenAnswer(inv -> {
        SendMessage sm = inv.getArgument(0);
        Message m = new Message();
        m.setMessageId(ids.incrementAndGet());
        m.setText(sm.getText());
        Chat chat = new Chat();
        chat.setId(Long.parseLong(sm.getChatId()));
        m.setChat(chat);
        return m;
      });
      return sender;
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  public static Chat chat(long id, String type) {
    Chat chat = new Chat();
    chat.setId(id);
    chat.setType(type);
    return chat;
  }

  public static Message message(String text, long userId, int messageId) {
    return message(Long.parseLong(CHAT), "supergroup", text, userId, messageId);
  }

  public static Message message(long chatId, String type, String text, long userId,
                                int messageId) {
    Message m = new Message();
    m.setMessageId(messageId);
    m.setText(text);
    m.setChat(chat(chatId, type));
    User from = new User();
    from.setId(userId);
    from.setFirstName("User" + userId);
    from.setIsBot(false);
    m.setFrom(from);
    return m;
  }

  public static TelegramMessageEntity entity(String text, long userId, AbsSender sender) {
    return new TelegramMessageEntity(message(text, userId, 1), null, sender);
  }
}
