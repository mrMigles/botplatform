package ru.holyway.botplatform.storage.memory;

import ru.holyway.botplatform.storage.ScriptRecord;
import ru.holyway.botplatform.storage.ScriptStore;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

public class MemoryScriptStore implements ScriptStore {

  private final Map<String, ScriptRecord> records = new ConcurrentHashMap<>();
  /* keeps insertion order stable, like the legacy list storage */
  private final Map<String, Long> sequence = new ConcurrentHashMap<>();
  private final AtomicLong counter = new AtomicLong();

  @Override
  public List<ScriptRecord> findAll() {
    return sorted(new ArrayList<>(records.values()));
  }

  @Override
  public List<ScriptRecord> findByChat(String chatId) {
    return sorted(records.values().stream().filter(r -> r.chatId().equals(chatId)).toList());
  }

  @Override
  public Optional<ScriptRecord> findById(String id) {
    return Optional.ofNullable(records.get(id));
  }

  @Override
  public ScriptRecord insert(ScriptRecord record) {
    ScriptRecord stored = record.id() == null ? record.withId(ru.holyway.botplatform.storage.Ids.newId()) : record;
    records.put(stored.id(), stored);
    sequence.put(stored.id(), counter.incrementAndGet());
    return stored;
  }

  @Override
  public void update(ScriptRecord record) {
    records.computeIfPresent(record.id(), (k, v) -> record);
  }

  @Override
  public boolean delete(String id) {
    sequence.remove(id);
    return records.remove(id) != null;
  }

  @Override
  public long deleteByChat(String chatId) {
    List<String> ids = records.values().stream().filter(r -> r.chatId().equals(chatId))
        .map(ScriptRecord::id).toList();
    ids.forEach(this::delete);
    return ids.size();
  }

  @Override
  public long count() {
    return records.size();
  }

  private List<ScriptRecord> sorted(List<ScriptRecord> list) {
    List<ScriptRecord> copy = new ArrayList<>(list);
    copy.sort((a, b) -> Long.compare(sequence.getOrDefault(a.id(), 0L),
        sequence.getOrDefault(b.id(), 0L)));
    return copy;
  }
}
