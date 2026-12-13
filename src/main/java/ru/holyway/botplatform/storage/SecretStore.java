package ru.holyway.botplatform.storage;

import java.util.Map;

/**
 * Secrets set with /put. The scope is a chat id; in a private chat the chat id equals the user
 * id, so personal secrets of a script owner are reachable from any chat via fallback.
 */
public interface SecretStore {

  String get(String scope, String key);

  /** {@code value == null} removes the secret. */
  void put(String scope, String key, String value);

  Map<String, String> list(String scope);
}
