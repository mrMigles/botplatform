package ru.holyway.botplatform;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.telegram.telegrambots.meta.TelegramBotsApi;
import org.telegram.telegrambots.meta.generics.BotSession;
import org.telegram.telegrambots.updatesreceivers.DefaultBotSession;
import ru.holyway.botplatform.command.CommandRouter;
import ru.holyway.botplatform.config.BotProperties;
import ru.holyway.botplatform.config.StorageConfiguration.MigrationRunner;
import ru.holyway.botplatform.runtime.ScriptRuntime;
import ru.holyway.botplatform.stats.StatsCollector;
import ru.holyway.botplatform.storage.LeaseStore;
import ru.holyway.botplatform.telegram.LeaderElection;
import ru.holyway.botplatform.telegram.TelegramBot;

import java.net.InetAddress;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Startup order: legacy data migration, script compilation, leader election. Only the leader
 * polls Telegram and runs cron scripts; standby instances take over when it disappears.
 */
public class BotLifecycle implements SmartLifecycle {

  private static final Logger LOGGER = LoggerFactory.getLogger(BotLifecycle.class);

  private final BotProperties properties;
  private final MigrationRunner migration;
  private final ScriptRuntime runtime;
  private final StatsCollector stats;
  private final TelegramBot bot;
  private final CommandRouter commands;
  private final LeaderElection election;
  private final ScheduledExecutorService housekeeping = Executors.newSingleThreadScheduledExecutor(
      r -> {
        Thread t = new Thread(r, "housekeeping");
        t.setDaemon(true);
        return t;
      });
  private volatile BotSession session;
  private volatile boolean running;

  public BotLifecycle(BotProperties properties, MigrationRunner migration, ScriptRuntime runtime,
                      StatsCollector stats, TelegramBot bot, CommandRouter commands,
                      LeaseStore leases) {
    this.properties = properties;
    this.migration = migration;
    this.runtime = runtime;
    this.stats = stats;
    this.bot = bot;
    this.commands = commands;
    this.election = new LeaderElection(leases, properties.ha(), instanceId(properties),
        new LeaderElection.Listener() {
          @Override
          public void onGranted() {
            becomeLeader();
          }

          @Override
          public void onRevoked() {
            stepDown();
          }
        });
  }

  static String instanceId(BotProperties properties) {
    if (!properties.ha().instanceId().isBlank()) {
      return properties.ha().instanceId();
    }
    String host;
    try {
      host = InetAddress.getLocalHost().getHostName();
    } catch (Exception e) {
      host = "bot";
    }
    return host + "-" + UUID.randomUUID().toString().substring(0, 8);
  }

  @Override
  public void start() {
    try {
      migration.run();
    } catch (Exception e) {
      // never lose data silently: without migrated scripts the bot must not start polling
      throw new IllegalStateException("Legacy data migration failed", e);
    }
    runtime.loadAll();
    housekeeping.scheduleWithFixedDelay(stats::flush, 30, 30, TimeUnit.SECONDS);
    if (!properties.isMemoryStorage()) {
      housekeeping.scheduleWithFixedDelay(this::syncScripts, 15, 15, TimeUnit.SECONDS);
    }
    if (properties.telegram().configured()) {
      election.start();
    } else {
      LOGGER.warn("TELEGRAM_BOT_NAME / TELEGRAM_BOT_TOKEN are not set, the bot will not poll");
    }
    running = true;
  }

  private void syncScripts() {
    try {
      runtime.sync();
    } catch (Exception e) {
      LOGGER.warn("Script sync failed: {}", e.getMessage());
    }
  }

  private synchronized void becomeLeader() {
    syncScripts();
    try {
      TelegramBotsApi api = new TelegramBotsApi(DefaultBotSession.class);
      session = api.registerBot(bot);
      runtime.startScheduling(bot);
      commands.publishMenu(bot);
      LOGGER.info("Polling Telegram as @{}", bot.getBotUsername());
    } catch (Exception e) {
      LOGGER.error("Could not start polling", e);
    }
  }

  private synchronized void stepDown() {
    runtime.stopScheduling();
    if (session != null && session.isRunning()) {
      session.stop();
    }
    session = null;
  }

  @Override
  public void stop() {
    running = false;
    election.stop();
    housekeeping.shutdownNow();
    bot.shutdown();
    stats.flush();
  }

  @Override
  public boolean isRunning() {
    return running;
  }

  public boolean isLeader() {
    return election.isLeader();
  }

  public String instance() {
    return election.instanceId();
  }
}
