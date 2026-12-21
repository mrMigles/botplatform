package ru.holyway.botplatform.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import ru.holyway.botplatform.command.CommandRouter;
import ru.holyway.botplatform.command.HelpCommands;
import ru.holyway.botplatform.command.HelpUi;
import ru.holyway.botplatform.command.ScriptCommands;
import ru.holyway.botplatform.command.ScriptListUi;
import ru.holyway.botplatform.command.ScriptViews;
import ru.holyway.botplatform.command.SecretCommands;
import ru.holyway.botplatform.runtime.DefaultScriptServices;
import ru.holyway.botplatform.runtime.PermissionService;
import ru.holyway.botplatform.runtime.ScriptRuntime;
import ru.holyway.botplatform.scripting.ScriptServices;
import ru.holyway.botplatform.scripting.engine.ScriptEngine;
import ru.holyway.botplatform.scripting.engine.groovy.GroovyDslEngine;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngine;
import ru.holyway.botplatform.scripting.http.ScriptHttpClient;
import ru.holyway.botplatform.stats.StatsCollector;
import ru.holyway.botplatform.storage.ChatInfoStore;
import ru.holyway.botplatform.storage.ChatKvStore;
import ru.holyway.botplatform.storage.ErrorLogStore;
import ru.holyway.botplatform.storage.ScriptStore;
import ru.holyway.botplatform.storage.SecretStore;
import ru.holyway.botplatform.storage.StatsStore;
import ru.holyway.botplatform.scripting.ExamplesCatalog;
import ru.holyway.botplatform.scripting.ScriptCatalog;
import ru.holyway.botplatform.telegram.InlineCatalog;
import ru.holyway.botplatform.telegram.TelegramBot;
import ru.holyway.botplatform.telegram.UpdateRouter;

import java.util.List;

@Configuration
@EnableConfigurationProperties(BotProperties.class)
public class BotConfiguration {

  @Bean
  public TelegramBot telegramBot(BotProperties properties) {
    return new TelegramBot(properties);
  }

  @Bean(destroyMethod = "shutdown")
  public TaskScheduler scriptScheduler() {
    ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
    scheduler.setPoolSize(4);
    scheduler.setThreadNamePrefix("script-cron-");
    scheduler.setRemoveOnCancelPolicy(true);
    scheduler.initialize();
    return scheduler;
  }

  @Bean(destroyMethod = "close")
  public ScriptHttpClient scriptHttpClient(BotProperties properties) {
    return new ScriptHttpClient(properties.scripts().http());
  }

  @Bean
  public StatsCollector statsCollector(StatsStore statsStore) {
    return new StatsCollector(statsStore);
  }

  @Bean
  public PermissionService permissionService(TelegramBot bot, BotProperties properties) {
    return new PermissionService(() -> bot, properties);
  }

  @Bean
  public ScriptServices scriptServices(ChatKvStore kv, SecretStore secrets, ScriptHttpClient http,
                                       PermissionService permissions, StatsCollector stats,
                                       StatsStore statsStore, BotProperties properties) {
    return new DefaultScriptServices(kv, secrets, http, permissions, stats, statsStore,
        properties);
  }

  @Bean
  public GroovyDslEngine groovyDslEngine() {
    return new GroovyDslEngine();
  }

  @Bean(destroyMethod = "close")
  public JsScriptEngine jsScriptEngine(BotProperties properties) {
    return new JsScriptEngine(properties);
  }

  @Bean
  public ScriptRuntime scriptRuntime(List<ScriptEngine> engines, ScriptStore store,
                                     ScriptServices services, StatsCollector stats,
                                     ErrorLogStore errors, TaskScheduler scriptScheduler,
                                     BotProperties properties, PermissionService permissions) {
    return new ScriptRuntime(engines, store, services, stats, errors, scriptScheduler,
        properties, permissions);
  }

  @Bean
  public ScriptViews scriptViews(StatsStore statsStore, StatsCollector stats,
                                 PermissionService permissions, BotProperties properties,
                                 ScriptRuntime runtime) {
    return new ScriptViews(statsStore, stats, permissions, properties, runtime);
  }

  @Bean
  public CommandRouter commandRouter(BotProperties properties, ScriptRuntime runtime,
                                     ScriptViews views, ErrorLogStore errors,
                                     SecretStore secrets, PermissionService permissions,
                                     List<CommandPlugin> plugins, InlineCatalog inline) {
    CommandRouter router = new CommandRouter(properties.telegram().username());
    ScriptCommands scripts = new ScriptCommands(runtime, views, errors,
        properties.telegram().username());
    SecretCommands secretCommands = new SecretCommands(secrets, permissions);
    router.register(new HelpUi(router::describe, properties.telegram().username()))
        .register(new ScriptListUi(runtime, views, errors))
        .register(scripts.js(HelpCommands.jsHelp()))
        .register(HelpCommands.jsHelp())
        .register(HelpCommands.jsExamples())
        .register(HelpCommands.scriptHelp())
        .register(HelpCommands.scriptExamples())
        .register(inline)
        .register(scripts.shareCommand())
        .register(scripts.trashCommand())
        .register(scripts.removeCommand())
        .register(scripts.whoCommand())
        .register(scripts.clearCommand())
        .register(scripts.logsCommand())
        .register(secretCommands.put())
        .register(secretCommands.get())
        .register(scripts.idCommand())
        .scriptCommands(scripts);
    plugins.forEach(plugin -> plugin.register(router));
    return router;
  }

  @Bean
  public ExamplesCatalog examplesCatalog() {
    return new ExamplesCatalog();
  }

  @Bean
  public InlineCatalog inlineCatalog(ScriptCatalog catalog, TelegramBot bot, ScriptRuntime runtime,
                                     ScriptViews views, BotProperties properties) {
    InlineCatalog inline = new InlineCatalog(catalog, bot, runtime, views,
        properties.telegram().username());
    bot.setInlineHandler(inline);
    return inline;
  }

  @Bean
  public UpdateRouter updateRouter(CommandRouter commands, ScriptRuntime runtime,
                                   StatsCollector stats, ChatInfoStore chats, TelegramBot bot,
                                   PermissionService permissions) {
    UpdateRouter router = new UpdateRouter(commands, runtime, stats, chats);
    router.onMembershipChange(permissions::invalidateMember);
    bot.setHandler(router);
    return router;
  }

  /** Extension point for features living in their own packages (AI agent, admin stats). */
  public interface CommandPlugin {
    void register(CommandRouter router);
  }
}
