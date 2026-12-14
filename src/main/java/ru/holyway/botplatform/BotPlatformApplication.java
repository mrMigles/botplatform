package ru.holyway.botplatform;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.groovy.template.GroovyTemplateAutoConfiguration;
import org.springframework.context.annotation.Bean;
import ru.holyway.botplatform.command.CommandRouter;
import ru.holyway.botplatform.config.BotProperties;
import ru.holyway.botplatform.config.StorageConfiguration.MigrationRunner;
import ru.holyway.botplatform.runtime.ScriptRuntime;
import ru.holyway.botplatform.stats.StatsCollector;
import ru.holyway.botplatform.storage.LeaseStore;
import ru.holyway.botplatform.telegram.TelegramBot;

@SpringBootApplication(exclude = GroovyTemplateAutoConfiguration.class)
public class BotPlatformApplication {

  public static void main(String[] args) {
    System.setProperty("java.awt.headless", "true");
    System.setProperty("polyglot.engine.WarnInterpreterOnly", "false");
    SpringApplication.run(BotPlatformApplication.class, args);
  }

  @Bean
  public BotLifecycle botLifecycle(BotProperties properties, MigrationRunner migration,
                                   ScriptRuntime runtime, StatsCollector stats, TelegramBot bot,
                                   CommandRouter commands, LeaseStore leases) {
    return new BotLifecycle(properties, migration, runtime, stats, bot, commands, leases);
  }
}
