package ru.holyway.botplatform.runtime;

import ru.holyway.botplatform.scripting.ScriptServices;
import ru.holyway.botplatform.scripting.http.ScriptHttpClient;
import ru.holyway.botplatform.storage.ChatKvStore;
import ru.holyway.botplatform.storage.SecretStore;
import ru.holyway.botplatform.storage.memory.MemoryChatKvStore;
import ru.holyway.botplatform.storage.memory.MemorySecretStore;

/**
 * Throw-away services for dry runs (tests, AI agent self-checks): own in-memory store, no
 * access to other chats. Secrets fall back to a read-only view of the real ones, so scripts that
 * need API keys can be tested.
 */
public class IsolatedScriptServices implements ScriptServices {

  private final ChatKvStore kv = new MemoryChatKvStore();
  private final SecretStore secrets;
  private final int maxActions;
  private final ScriptHttpClient http;

  public IsolatedScriptServices(SecretStore realSecrets, int maxActions) {
    this(realSecrets, maxActions, null);
  }

  /** @param http real HTTP client for interactive playground runs, null to forbid HTTP */
  public IsolatedScriptServices(SecretStore realSecrets, int maxActions, ScriptHttpClient http) {
    this.maxActions = maxActions;
    this.http = http;
    MemorySecretStore local = new MemorySecretStore();
    this.secrets = new SecretStore() {
      @Override
      public String get(String scope, String key) {
        String value = local.get(scope, key);
        return value != null || realSecrets == null ? value : realSecrets.get(scope, key);
      }

      @Override
      public void put(String scope, String key, String value) {
        local.put(scope, key, value);
      }

      @Override
      public java.util.Map<String, String> list(String scope) {
        return local.list(scope);
      }
    };
  }

  @Override
  public ChatKvStore kv() {
    return kv;
  }

  @Override
  public SecretStore secrets() {
    return secrets;
  }

  @Override
  public ScriptHttpClient http() {
    if (http != null) {
      return http;
    }
    throw new IllegalStateException("Use the harness HTTP executor");
  }

  @Override
  public void checkChatAccess(String scriptChatId, long ownerId, String targetChatId,
                              boolean admin) {
    throw new SecurityException("В тестовом прогоне нельзя действовать в других чатах");
  }

  @Override
  public void checkOwnChatAdmin(String chatId, long ownerId, String source) {
    // test runs act on a recording gateway only
  }

  @Override
  public int maxActionsPerExecution() {
    return maxActions;
  }

  @Override
  public String metrics(String chatId) {
    return "";
  }
}
