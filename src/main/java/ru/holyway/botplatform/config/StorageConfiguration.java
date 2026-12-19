package ru.holyway.botplatform.config;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;
import ru.holyway.botplatform.storage.AiRequestStore;
import ru.holyway.botplatform.storage.CatalogStore;
import ru.holyway.botplatform.storage.ChatInfoStore;
import ru.holyway.botplatform.storage.ChatKvStore;
import ru.holyway.botplatform.storage.EncryptingSecretStore;
import ru.holyway.botplatform.storage.ErrorLogStore;
import ru.holyway.botplatform.storage.LeaseStore;
import ru.holyway.botplatform.storage.LegacyDataMigration;
import ru.holyway.botplatform.storage.ScriptStore;
import ru.holyway.botplatform.storage.SecretStore;
import ru.holyway.botplatform.storage.StatsStore;
import ru.holyway.botplatform.storage.memory.*;
import ru.holyway.botplatform.storage.mongo.*;

/** Mongo (default) or in-memory storage, selected by {@code bot.storage} / DATATYPE. */
@Configuration
public class StorageConfiguration {

  private final BotProperties properties;
  private final ObjectProvider<MongoTemplate> mongo;

  public StorageConfiguration(BotProperties properties, ObjectProvider<MongoTemplate> mongo) {
    this.properties = properties;
    this.mongo = mongo;
  }

  private boolean memory() {
    return properties.isMemoryStorage();
  }

  @Bean
  public CatalogStore catalogStore() {
    return memory() ? new MemoryCatalogStore() : new MongoCatalogStore(mongo.getObject());
  }

  @Bean
  public ScriptStore scriptStore() {
    return memory() ? new MemoryScriptStore() : new MongoScriptStore(mongo.getObject());
  }

  @Bean
  public ChatKvStore chatKvStore() {
    return memory() ? new MemoryChatKvStore() : new MongoChatKvStore(mongo.getObject());
  }

  @Bean
  public SecretStore secretStore() {
    SecretStore raw = memory() ? new MemorySecretStore() : new MongoSecretStore(mongo.getObject());
    return new EncryptingSecretStore(raw, properties.secretsKey());
  }

  @Bean
  public ErrorLogStore errorLogStore() {
    return memory() ? new MemoryErrorLogStore() : new MongoErrorLogStore(mongo.getObject());
  }

  @Bean
  public ru.holyway.botplatform.storage.SentMessageStore sentMessageStore() {
    ru.holyway.botplatform.storage.SentMessageStore store = memory()
        ? new ru.holyway.botplatform.storage.memory.MemorySentMessageStore()
        : new ru.holyway.botplatform.storage.mongo.MongoSentMessageStore(mongo.getObject());
    ru.holyway.botplatform.runtime.SentMessages.install(store);
    return store;
  }

  @Bean
  public StatsStore statsStore() {
    return memory() ? new MemoryStatsStore() : new MongoStatsStore(mongo.getObject());
  }

  @Bean
  public ChatInfoStore chatInfoStore() {
    return memory() ? new MemoryChatInfoStore() : new MongoChatInfoStore(mongo.getObject());
  }

  @Bean
  public AiRequestStore aiRequestStore() {
    return memory() ? new MemoryAiRequestStore() : new MongoAiRequestStore(mongo.getObject());
  }

  @Bean
  public LeaseStore leaseStore() {
    return memory() ? new MemoryLeaseStore() : new MongoLeaseStore(mongo.getObject());
  }

  @Bean
  public ru.holyway.botplatform.storage.WebAuthStore webAuthStore() {
    return memory() ? new MemoryWebAuthStore() : new MongoWebAuthStore(mongo.getObject());
  }

  /** Null in memory mode. */
  @Bean
  public MigrationRunner migrationRunner(ScriptStore scripts, ChatKvStore kv,
                                         SecretStore secrets) {
    return memory() ? new MigrationRunner(null)
        : new MigrationRunner(new LegacyDataMigration(mongo.getObject(), scripts, kv, secrets));
  }

  public record MigrationRunner(LegacyDataMigration migration) {
    public void run() {
      if (migration != null) {
        migration.run();
      }
    }
  }
}
