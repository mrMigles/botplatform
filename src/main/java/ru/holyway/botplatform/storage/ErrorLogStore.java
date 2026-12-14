package ru.holyway.botplatform.storage;

import java.time.Instant;
import java.util.List;

public interface ErrorLogStore {

  void append(ScriptError error);

  /** Most recent first. */
  List<ScriptError> recent(String chatId, int limit);

  List<ScriptError> recentForScript(String scriptId, int limit);

  long countSince(Instant since);
}
