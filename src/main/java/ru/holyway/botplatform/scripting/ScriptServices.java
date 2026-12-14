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

  /**
   * Admin-only actions in the script's own chat (deleting or editing messages the scripts did
   * not send, pinning, renaming the chat): the bot is an administrator, so a script may use those
   * powers only if its author is one too. Denies unless an implementation decides otherwise.
   *
   * @param source the script source (frozen legacy scripts keep their powers), may be null
   */
  default void checkOwnChatAdmin(String chatId, long ownerId, String source) {
    throw new SecurityException("Действие доступно только скриптам администраторов чата");
  }

  /**
   * Chat secrets (/put in a group) are set by chat administrators; scripts written by ordinary
   * members must not read them. Legacy scripts without an owner keep access.
   */
  default boolean mayReadChatSecrets(String chatId, long ownerId) {
    return true;
  }

  /** Human readable execution statistics of a chat (for the {@code metrics()} DSL function). */
  String metrics(String chatId);
}
