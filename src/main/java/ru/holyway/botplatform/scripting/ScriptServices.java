package ru.holyway.botplatform.scripting;

import ru.holyway.botplatform.scripting.http.ScriptHttpClient;
import ru.holyway.botplatform.storage.ChatKvStore;
import ru.holyway.botplatform.storage.SecretStore;

/**
 * Platform services available to a running script. Injected into every {@link ScriptContext}
 * by the runtime, so DSL objects stay stateless and engine independent.
 */
public interface ScriptServices {

  ChatKvStore kv();

  SecretStore secrets();

  ScriptHttpClient http();

  /** Checks that the script owner may act in a chat other than the one the script lives in. */
  void checkChatAccess(String scriptChatId, long ownerId, String targetChatId, boolean admin);

  int maxActionsPerExecution();

  /** Human readable execution statistics of a chat (for the {@code metrics()} DSL function). */
  String metrics(String chatId);
}
