package ru.holyway.botplatform.storage;

import java.time.Instant;
import java.util.Objects;

/**
 * A persisted script. {@code source} is exactly what the user wrote (no escaping, no owner
 * suffix) - the engine is responsible for any compile-time transformation.
 *
 * @param engine  {@code groovy} (v1 DSL) or {@code js} (v2)
 * @param feature optional group name; scripts created together (e.g. by the AI agent) share it
 * @param origin  where the script came from: chat, ai, migration
 */
public record ScriptRecord(
    String id,
    String chatId,
    String engine,
    String source,
    long ownerId,
    String feature,
    String name,
    boolean enabled,
    String origin,
    Instant createdAt,
    Instant updatedAt) {

  public static final String ENGINE_GROOVY = "groovy";
  public static final String ENGINE_JS = "js";

  public ScriptRecord {
    Objects.requireNonNull(chatId, "chatId");
    Objects.requireNonNull(engine, "engine");
    Objects.requireNonNull(source, "source");
  }

  public ScriptRecord withId(String newId) {
    return new ScriptRecord(newId, chatId, engine, source, ownerId, feature, name, enabled, origin,
        createdAt, updatedAt);
  }

  public ScriptRecord withSource(String newSource, Instant now) {
    return new ScriptRecord(id, chatId, engine, newSource, ownerId, feature, name, enabled, origin,
        createdAt, now);
  }

  public ScriptRecord withOwner(long newOwner) {
    return new ScriptRecord(id, chatId, engine, source, newOwner, feature, name, enabled, origin,
        createdAt, updatedAt);
  }

  public ScriptRecord withEnabled(boolean value, Instant now) {
    return new ScriptRecord(id, chatId, engine, source, ownerId, feature, name, value, origin,
        createdAt, now);
  }

  public ScriptRecord withMeta(String newName, String newFeature, Instant now) {
    return new ScriptRecord(id, chatId, engine, source, ownerId, newFeature, newName, enabled,
        origin, createdAt, now);
  }

  public ScriptRecord withFeature(String newFeature, Instant now) {
    return new ScriptRecord(id, chatId, engine, source, ownerId, newFeature, name, enabled, origin,
        createdAt, now);
  }

  /** Short human readable title for lists. */
  public String title() {
    if (name != null && !name.isBlank()) {
      return name;
    }
    String oneLine = source.replaceAll("\\s+", " ").trim();
    return oneLine.length() > 60 ? oneLine.substring(0, 57) + "..." : oneLine;
  }
}
