package ru.holyway.botplatform.storage;

import java.time.Instant;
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

  /** Share links refer to exact revisions, never to the source chat's credentials. */
  record Revision(String id, Instant updatedAt) { }
  record Share(String id, String chatId, List<Revision> scripts, Instant at) { }
  record Deleted(String id, ScriptRecord script, String title, long deletedBy, Instant at,
                 Integer messageId) { }

  void saveShare(Share share);
  Optional<Share> share(String token);

  void rememberMessage(String id, int messageId);
  Integer originalMessage(String id);

  void archive(Deleted deleted);
  List<Deleted> trash(String chatId);
  void forget(String id);
}
