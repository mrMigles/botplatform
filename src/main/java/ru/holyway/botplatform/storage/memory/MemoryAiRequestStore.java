package ru.holyway.botplatform.storage.memory;

import ru.holyway.botplatform.storage.AiRequest;
import ru.holyway.botplatform.storage.AiRequestStore;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class MemoryAiRequestStore implements AiRequestStore {

  private final Map<String, AiRequest> requests = new ConcurrentHashMap<>();

  @Override
  public AiRequest insert(AiRequest request) {
    AiRequest stored = request.id() != null ? request : new AiRequest(
        UUID.randomUUID().toString(), request.chatId(), request.userId(), request.prompt(),
        request.status(), request.feature(), request.details(), request.iterations(),
        request.createdAt(), request.finishedAt());
    requests.put(stored.id(), stored);
    return stored;
  }

  @Override
  public java.util.Optional<AiRequest> findById(String id) {
    return java.util.Optional.ofNullable(requests.get(id));
  }

  @Override
  public void update(AiRequest request) {
    requests.put(request.id(), request);
  }

  @Override
  public long countByUserSince(long userId, Instant since) {
    return requests.values().stream()
        .filter(r -> r.userId() == userId && !r.createdAt().isBefore(since)
            && !AiRequest.REJECTED.equals(r.status())).count();
  }

  @Override
  public long countByChatSince(String chatId, Instant since) {
    return requests.values().stream()
        .filter(r -> r.chatId().equals(chatId) && !r.createdAt().isBefore(since)
            && !AiRequest.REJECTED.equals(r.status())).count();
  }

  @Override
  public List<AiRequest> since(Instant since) {
    return requests.values().stream().filter(r -> !r.createdAt().isBefore(since)).toList();
  }
}
