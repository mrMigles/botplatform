package ru.holyway.botplatform.storage.memory;

import ru.holyway.botplatform.storage.ChatKvStore;
import ru.holyway.botplatform.storage.Values;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

public class MemoryChatKvStore implements ChatKvStore {

  private final Map<String, Map<String, Object>> data = new ConcurrentHashMap<>();

  private Map<String, Object> chat(String chatId) {
    return data.computeIfAbsent(chatId, k -> new ConcurrentHashMap<>());
  }

  @Override
  public Object get(String chatId, String key) {
    Map<String, Object> map = data.get(chatId);
    return map == null ? null : map.get(key);
  }

  @Override
  public void put(String chatId, String key, Object value) {
    if (value == null) {
      remove(chatId, key);
    } else {
      chat(chatId).put(key, value);
    }
  }

  @Override
  public long increment(String chatId, String key, long delta) {
    Object result = chat(chatId).merge(key, delta,
        (old, d) -> Values.toLong(old) + (Long) d);
    return Values.toLong(result);
  }

  @Override
  public boolean remove(String chatId, String key) {
    Map<String, Object> map = data.get(chatId);
    return map != null && map.remove(key) != null;
  }

  @Override
  public Map<String, Object> list(String chatId, int limit) {
    Map<String, Object> result = new LinkedHashMap<>();
    new TreeMap<>(data.getOrDefault(chatId, Map.of())).entrySet().stream().limit(limit)
        .forEach(e -> result.put(e.getKey(), e.getValue()));
    return result;
  }
}
