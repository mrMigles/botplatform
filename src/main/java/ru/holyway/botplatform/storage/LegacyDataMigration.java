package ru.holyway.botplatform.storage;

import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One-time move of the legacy single-document storage ({@code jSettings/_id=1}, where all chats'
 * scripts, script map and secrets lived in one huge document rewritten on every change) into
 * dedicated collections. The legacy document is never modified or deleted, so the migration is
 * safe to re-run and a rollback to the old version keeps working.
 *
 * <p>Idempotent: scripts get deterministic ids and every write is an upsert, so a crashed run
 * can simply be repeated.
 */
public class LegacyDataMigration {

  private static final Logger LOGGER = LoggerFactory.getLogger(LegacyDataMigration.class);

  static final String LEGACY_COLLECTION = "jSettings";
  static final String MIGRATIONS = "migrations";
  static final String MIGRATION_ID = "legacy-jsettings-v1";
  private static final Pattern OWNER = Pattern.compile("\\.owner\\((\\d*)\\)");

  private final MongoTemplate mongo;
  private final ScriptStore scripts;
  private final ChatKvStore kv;
  private final SecretStore secrets;

  public LegacyDataMigration(MongoTemplate mongo, ScriptStore scripts, ChatKvStore kv,
                             SecretStore secrets) {
    this.mongo = mongo;
    this.scripts = scripts;
    this.kv = kv;
    this.secrets = secrets;
  }

  public void run() {
    if (!claim()) {
      return;
    }
    Document legacy = mongo.findById("1", Document.class, LEGACY_COLLECTION);
    if (legacy == null) {
      finish(new Document("legacyFound", false));
      LOGGER.info("No legacy settings document found, nothing to migrate");
      return;
    }
    Result result = migrate(legacy, scripts, kv, secrets);
    finish(new Document("legacyFound", true).append("scripts", result.scripts)
        .append("kv", result.kv).append("secrets", result.secrets)
        .append("failed", result.failed));
    LOGGER.info("Legacy data migrated: {} scripts, {} map values, {} secrets, {} failed",
        result.scripts, result.kv, result.secrets, result.failed);
  }

  /** Pure conversion logic, separated from Mongo plumbing for tests. */
  static Result migrate(Document legacy, ScriptStore scripts, ChatKvStore kv,
                        SecretStore secrets) {
    Result result = new Result();
    Instant base = Instant.parse("2020-01-01T00:00:00Z");
    long sequence = 0;
    Document chatScripts = legacy.get("scripts", Document.class);
    if (chatScripts != null) {
      for (Map.Entry<String, Object> chat : chatScripts.entrySet()) {
        String chatId = unescapeKey(chat.getKey());
        if (!(chat.getValue() instanceof List<?> list)) {
          continue;
        }
        for (int i = 0; i < list.size(); i++) {
          if (!(list.get(i) instanceof String stored) || stored.isBlank()) {
            result.failed++;
            continue;
          }
          Instant created = base.plusMillis(sequence++);
          ScriptRecord record = new ScriptRecord(legacyId(chatId, i, stored), chatId,
              ScriptRecord.ENGINE_GROOVY, legacySource(stored), legacyOwner(stored), null, null,
              true, "migration", created, created);
          scripts.findById(record.id()).ifPresentOrElse(existing -> { }, () -> scripts.insert(record));
          result.scripts++;
        }
      }
    }
    Document scriptMap = legacy.get("scriptMap", Document.class);
    if (scriptMap != null) {
      for (Map.Entry<String, Object> chat : scriptMap.entrySet()) {
        if (chat.getValue() instanceof Document values) {
          for (Map.Entry<String, Object> entry : values.entrySet()) {
            if (entry.getValue() != null) {
              kv.put(unescapeKey(chat.getKey()), unescapeKey(entry.getKey()), entry.getValue());
              result.kv++;
            }
          }
        }
      }
    }
    Document secretStorage = legacy.get("secretStorage", Document.class);
    if (secretStorage != null) {
      for (Map.Entry<String, Object> scope : secretStorage.entrySet()) {
        if (scope.getValue() instanceof Document values) {
          for (Map.Entry<String, Object> entry : values.entrySet()) {
            if (entry.getValue() != null) {
              secrets.put(unescapeKey(scope.getKey()), unescapeKey(entry.getKey()),
                  String.valueOf(entry.getValue()));
              result.secrets++;
            }
          }
        }
      }
    }
    return result;
  }

  /** Legacy stored {@code $} escaped as {@code \$} and appended {@code .owner(id)}. */
  static String legacySource(String stored) {
    return OWNER.matcher(stored).replaceAll("").replace("\\$", "$");
  }

  static long legacyOwner(String stored) {
    Matcher m = OWNER.matcher(stored);
    long owner = 0;
    while (m.find()) {
      owner = m.group(1).isEmpty() ? 0 : Long.parseLong(m.group(1));
    }
    return owner;
  }

  /** Map keys with dots were written by Spring Data as {@code \+}. */
  static String unescapeKey(String key) {
    return key.replace("\\+", ".");
  }

  static String legacyId(String chatId, int index, String stored) {
    return "L" + UUID.nameUUIDFromBytes((chatId + "|" + index + "|" + stored)
        .getBytes(StandardCharsets.UTF_8)).toString().replace("-", "").substring(0, 12);
  }

  private boolean claim() {
    Document marker = mongo.findById(MIGRATION_ID, Document.class, MIGRATIONS);
    if (marker != null && "done".equals(marker.getString("status"))) {
      return false;
    }
    Date staleBefore = Date.from(Instant.now().minus(Duration.ofMinutes(10)));
    try {
      Document claimed = mongo.findAndModify(
          Query.query(Criteria.where("_id").is(MIGRATION_ID).orOperator(
              Criteria.where("status").is("running").and("startedAt").lt(staleBefore),
              Criteria.where("status").nin("running", "done"))),
          new Update().set("status", "running").set("startedAt", new Date()),
          FindAndModifyOptions.options().upsert(true).returnNew(true), Document.class, MIGRATIONS);
      return claimed != null;
    } catch (org.springframework.dao.DuplicateKeyException e) {
      LOGGER.info("Legacy migration is being executed by another instance");
      return false;
    }
  }

  private void finish(Document details) {
    mongo.upsert(Query.query(Criteria.where("_id").is(MIGRATION_ID)),
        new Update().set("status", "done").set("finishedAt", new Date()).set("details", details),
        MIGRATIONS);
  }

  static final class Result {
    int scripts;
    int kv;
    int secrets;
    int failed;

    List<Integer> asList() {
      return new ArrayList<>(List.of(scripts, kv, secrets, failed));
    }
  }
}
