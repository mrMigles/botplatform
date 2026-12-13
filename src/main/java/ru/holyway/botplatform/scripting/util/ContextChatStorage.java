package ru.holyway.botplatform.scripting.util;

import ru.holyway.botplatform.scripting.ScriptContext;
import ru.holyway.botplatform.storage.ChatKvStore;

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

  private static String stringOrNull(Object value) {
    return value == null ? null : value.toString();
  }
}
