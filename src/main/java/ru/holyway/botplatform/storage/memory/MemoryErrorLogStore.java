package ru.holyway.botplatform.storage.memory;

import ru.holyway.botplatform.storage.ErrorLogStore;
import ru.holyway.botplatform.storage.ScriptError;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedDeque;

public class MemoryErrorLogStore implements ErrorLogStore {

  private static final int MAX = 2000;
  private final Deque<ScriptError> errors = new ConcurrentLinkedDeque<>();

  @Override
  public void append(ScriptError error) {
    errors.addFirst(error);
    while (errors.size() > MAX) {
      errors.pollLast();
    }
  }

  @Override
  public List<ScriptError> recent(String chatId, int limit) {
    return errors.stream().filter(e -> e.chatId().equals(chatId)).limit(limit).toList();
  }

  @Override
  public List<ScriptError> recentForScript(String scriptId, int limit) {
    return errors.stream().filter(e -> Objects.equals(e.scriptId(), scriptId)).limit(limit)
        .toList();
  }

  @Override
  public long countSince(Instant since) {
    return new ArrayList<>(errors).stream().filter(e -> !e.at().isBefore(since)).count();
  }
}
