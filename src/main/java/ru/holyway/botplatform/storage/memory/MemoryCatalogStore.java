package ru.holyway.botplatform.storage.memory;

import ru.holyway.botplatform.storage.CatalogStore;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public class MemoryCatalogStore implements CatalogStore {
  private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
  private volatile boolean seeded;

  public List<Entry> visible(long user) {
    return entries.values().stream().filter(e -> !e.personal() || e.author() == user).toList();
  }

  public Optional<Entry> find(String id) {
    return Optional.ofNullable(entries.get(id));
  }

  public void save(Entry entry) {
    entries.put(entry.id(), entry);
  }

  public void delete(String id) {
    entries.remove(id);
  }

  public boolean seeded() {
    return seeded;
  }

  public void markSeeded() {
    seeded = true;
  }
}
