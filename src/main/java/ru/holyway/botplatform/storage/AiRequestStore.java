package ru.holyway.botplatform.storage;

import java.time.Instant;
import java.util.List;

public interface AiRequestStore {

  AiRequest insert(AiRequest request);

  java.util.Optional<AiRequest> findById(String id);

  void update(AiRequest request);

  long countByUserSince(long userId, Instant since);

  long countByChatSince(String chatId, Instant since);

  List<AiRequest> since(Instant since);
}
