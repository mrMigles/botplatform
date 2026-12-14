package ru.holyway.botplatform.scripting.util;

import ru.holyway.botplatform.scripting.ScriptContext;
import ru.holyway.botplatform.storage.SecretStore;

import java.util.function.Function;

/**
 * {@code secret.get("NAME")}: looks the value up in the current chat first, then in the personal
 * storage of the script owner (secrets saved with /put in a private chat with the bot).
 */
public class SecretChatStorage {

  private final SecretStore fallback;

  public SecretChatStorage() {
    this(null);
  }

  public SecretChatStorage(SecretStore fallback) {
    this.fallback = fallback;
  }

  public TextJoiner get(String key) {
    return TextJoiner.text(ctx -> lookup(ctx, key));
  }

  public TextJoiner get(Function<ScriptContext, Object> key) {
    return TextJoiner.text(ctx -> lookup(ctx, String.valueOf(key.apply(ctx))));
  }

  private String lookup(ScriptContext ctx, String key) {
    SecretStore store = ctx.hasServices() ? ctx.services().secrets() : fallback;
    String chatId = ctx.message.messageEntity.getChatId();
    long owner = ctx.script == null ? 0 : ctx.script.getOwner();
    boolean chatScope = !ctx.hasServices() || ctx.services().mayReadChatSecrets(chatId, owner);
    String value = chatScope ? store.get(chatId, key) : null;
    if (value == null && ctx.script != null && ctx.script.getOwner() != 0) {
      value = store.get(String.valueOf(ctx.script.getOwner()), key);
    }
    return value;
  }
}
