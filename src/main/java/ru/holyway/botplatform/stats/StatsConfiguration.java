package ru.holyway.botplatform.stats;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.holyway.botplatform.BotLifecycle;
import ru.holyway.botplatform.config.BotConfiguration.CommandPlugin;
import ru.holyway.botplatform.config.BotProperties;
import ru.holyway.botplatform.runtime.PermissionService;
import ru.holyway.botplatform.runtime.ScriptRuntime;
import ru.holyway.botplatform.storage.AiRequestStore;
import ru.holyway.botplatform.storage.ChatInfoStore;
import ru.holyway.botplatform.storage.StatsStore;
import ru.holyway.botplatform.telegram.TelegramBot;

import java.time.ZoneId;

@Configuration
public class StatsConfiguration {

  @Bean
  public StatsService statsService(StatsStore store, StatsCollector collector,
                                   ScriptRuntime runtime, ChatInfoStore chats,
                                   AiRequestStore ai, BotProperties properties) {
    return new StatsService(store, collector, runtime, chats, ai,
        ZoneId.of(properties.timezone()));
  }

  @Bean
  public CommandPlugin statsCommandPlugin(StatsService stats, StatsCollector collector,
                                          PermissionService permissions, TelegramBot bot,
                                          ObjectProvider<BotLifecycle> lifecycle,
                                          BotProperties properties) {
    String model = properties.ai().model().isBlank() ? properties.ai().provider()
        : properties.ai().provider() + " / " + properties.ai().model();
    StatsCommand command = new StatsCommand(stats, collector, permissions, () -> {
      BotLifecycle l = lifecycle.getIfAvailable();
      return new StatsCommand.SystemInfo(l == null ? "?" : l.instance(),
          l != null && l.isLeader(), bot.queueDepths(), model);
    });
    return router -> router.register(command);
  }
}
