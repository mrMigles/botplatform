package ru.holyway.botplatform.storage;

import java.util.List;
import java.util.Optional;

public interface ScriptStore {

  List<ScriptRecord> findAll();

  List<ScriptRecord> findByChat(String chatId);

  Optional<ScriptRecord> findById(String id);

  /** Inserts the record; generates an id when it is null. Returns the stored record. */
  ScriptRecord insert(ScriptRecord record);

  void update(ScriptRecord record);

  boolean delete(String id);

  long deleteByChat(String chatId);

  long count();
}
