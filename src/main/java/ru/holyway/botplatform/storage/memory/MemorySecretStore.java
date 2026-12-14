package ru.holyway.botplatform.storage.memory;

import ru.holyway.botplatform.storage.SecretStore;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

public class MemorySecretStore implements SecretStore {

  private final Map<String, Map<String, String>> data = new ConcurrentHashMap<>();

  @Override
  public String get(String scope, String key) {
    Map<String, String> map = data.get(scope);
    return map == null ? null : map.get(key);
  }

  @Override
  public void put(String scope, String key, String value) {
    if (value == null) {
      Map<String, String> map = data.get(scope);
      if (map != null) {
        map.remove(key);
      }
    } else {
      data.computeIfAbsent(scope, k -> new ConcurrentHashMap<>()).put(key, value);
    }
  }

  @Override
  public Map<String, String> list(String scope) {
    return new TreeMap<>(data.getOrDefault(scope, Map.of()));
  }
}
