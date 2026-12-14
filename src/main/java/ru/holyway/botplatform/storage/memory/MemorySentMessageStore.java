package ru.holyway.botplatform.storage.memory;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import ru.holyway.botplatform.storage.SentMessageStore;

import java.time.Duration;
import java.util.Optional;

public class MemorySentMessageStore implements SentMessageStore {

  private final Cache<String, String> sent = Caffeine.newBuilder()
      .expireAfterWrite(Duration.ofDays(30)).maximumSize(200_000).build();

  @Override
  public void record(String chatId, long messageId, String scriptId) {
    sent.put(chatId + ":" + messageId, scriptId);
  }

  @Override
  public Optional<String> scriptFor(String chatId, long messageId) {
    return Optional.ofNullable(sent.getIfPresent(chatId + ":" + messageId));
  }
}
