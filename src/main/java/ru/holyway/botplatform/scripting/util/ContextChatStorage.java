package ru.holyway.botplatform.scripting.util;

import ru.holyway.botplatform.scripting.ScriptContext;
import ru.holyway.botplatform.storage.ChatKvStore;

import ru.holyway.botplatform.scripting.entity.ArrayEntity;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

/** {@code map} DSL object: persistent key-value storage of the current chat. */
public class ContextChatStorage {

  private final ChatKvStore fallback;

  public ContextChatStorage() {
    this(null);
  }

  /** @param fallback store used when the context carries no services (unit tests). */
  public ContextChatStorage(ChatKvStore fallback) {
    this.fallback = fallback;
  }

  private ChatKvStore store(ScriptContext ctx) {
    return ctx.hasServices() ? ctx.services().kv() : fallback;
  }

  private static String chat(ScriptContext ctx) {
    return ctx.message.messageEntity.getChatId();
  }

  private static String key(Object key) {
    return String.valueOf(key);
  }

  public Consumer<ScriptContext> put(String key, String value) {
    return ctx -> store(ctx).put(chat(ctx), key, value);
  }

  public Consumer<ScriptContext> put(String key, Function<ScriptContext, Object> functionValue) {
    return ctx -> store(ctx).put(chat(ctx), key, functionValue.apply(ctx));
  }

  public Consumer<ScriptContext> put(Function<ScriptContext, Object> key,
                                     Function<ScriptContext, Object> functionValue) {
    return ctx -> store(ctx).put(chat(ctx), key(key.apply(ctx)), functionValue.apply(ctx));
  }

  public Consumer<ScriptContext> put(Function<ScriptContext, Object> key, String value) {
    return ctx -> store(ctx).put(chat(ctx), key(key.apply(ctx)), value);
  }

  public TextJoiner get(String key) {
    return TextJoiner.text(ctx -> stringOrNull(store(ctx).get(chat(ctx), key)));
  }

  public TextJoiner get(Function<ScriptContext, Object> key) {
    return TextJoiner.text(ctx -> stringOrNull(store(ctx).get(chat(ctx), key(key.apply(ctx)))));
  }

  /** New: atomic counter, e.g. {@code map.increment("score")}. */
  public Consumer<ScriptContext> increment(String key) {
    return increment(key, 1);
  }

  public Consumer<ScriptContext> increment(String key, long delta) {
    return ctx -> store(ctx).increment(chat(ctx), key, delta);
  }

  public Consumer<ScriptContext> increment(Function<ScriptContext, Object> key, long delta) {
    return ctx -> store(ctx).increment(chat(ctx), key(key.apply(ctx)), delta);
  }

  /** New: removes a value. */
  public Consumer<ScriptContext> remove(String key) {
    return ctx -> store(ctx).remove(chat(ctx), key);
  }

  public Consumer<ScriptContext> remove(Function<ScriptContext, Object> key) {
    return ctx -> store(ctx).remove(chat(ctx), key(key.apply(ctx)));
  }

  // ---- named sub-maps: map.put("prices", url, price), map.get("prices", url), map.iterate("prices")

  /** Max entries in one named sub-map. */
  static final int MAX_SUBMAP_ENTRIES = 500;

  /**
   * Puts {@code value} under {@code key} of the named sub-map {@code name}; a {@code null} value
   * removes the entry. Key and value may be plain values or DSL expressions.
   */
  public Consumer<ScriptContext> put(String name, Object key, Object value) {
    return ctx -> {
      String entryKey = key(resolve(key, ctx));
      Object resolved = resolve(value, ctx);
      synchronized (this) {
        Map<String, Object> sub = subMap(ctx, name);
        if (resolved == null) {
          sub.remove(entryKey);
        } else {
          if (!sub.containsKey(entryKey) && sub.size() >= MAX_SUBMAP_ENTRIES) {
            throw new IllegalStateException("map \"" + name + "\" is full (" + MAX_SUBMAP_ENTRIES
                + " entries)");
          }
          sub.put(entryKey, resolved.toString());
        }
        if (sub.isEmpty()) {
          store(ctx).remove(chat(ctx), name);
        } else {
          store(ctx).put(chat(ctx), name, sub);
        }
      }
    };
  }

  /** Value of {@code key} in the named sub-map, or {@code null}. */
  public TextJoiner get(String name, Object key) {
    return TextJoiner.text(ctx -> stringOrNull(subMap(ctx, name).get(key(resolve(key, ctx)))));
  }

  /** Keys of the named sub-map; use with {@code .forEach(...)} and {@code item()}. */
  public ArrayEntity iterate(String name) {
    return new ArrayEntity(ctx -> new ArrayList<>(subMap(ctx, name).keySet()));
  }

  /** Values of the named sub-map in key order. */
  public ArrayEntity values(String name) {
    return new ArrayEntity(ctx -> {
      List<String> values = new ArrayList<>();
      subMap(ctx, name).values().forEach(v -> values.add(String.valueOf(v)));
      return values;
    });
  }

  private Map<String, Object> subMap(ScriptContext ctx, String name) {
    Object raw = store(ctx).get(chat(ctx), name);
    Map<String, Object> result = new LinkedHashMap<>();
    if (raw instanceof Map<?, ?> existing) {
      existing.forEach((k, v) -> result.put(String.valueOf(k), v));
    }
    return result;
  }

  @SuppressWarnings("unchecked")
  private static Object resolve(Object value, ScriptContext ctx) {
    if (value instanceof Function<?, ?> function) {
      return ((Function<ScriptContext, Object>) function).apply(ctx);
    }
    return value;
  }

  private static String stringOrNull(Object value) {
    return value == null ? null : value.toString();
  }
}
