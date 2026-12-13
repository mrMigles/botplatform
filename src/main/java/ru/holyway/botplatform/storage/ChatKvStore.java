package ru.holyway.botplatform.storage;

import java.util.Map;

/** Per chat key-value storage available to scripts ({@code map} in v1, {@code store} in v2). */
public interface ChatKvStore {

  Object get(String chatId, String key);

  void put(String chatId, String key, Object value);

  /** Atomically adds {@code delta} to a numeric value (missing or non-numeric counts as 0). */
  long increment(String chatId, String key, long delta);

  boolean remove(String chatId, String key);

  /** Up to {@code limit} entries of the chat ordered by key. */
  Map<String, Object> list(String chatId, int limit);
}
