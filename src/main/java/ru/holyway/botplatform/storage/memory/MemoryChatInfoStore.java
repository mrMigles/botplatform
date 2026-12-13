package ru.holyway.botplatform.storage.memory;

import ru.holyway.botplatform.storage.ChatInfo;
import ru.holyway.botplatform.storage.ChatInfoStore;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public class MemoryChatInfoStore implements ChatInfoStore {

  private final Map<String, ChatInfo> chats = new ConcurrentHashMap<>();

  @Override
  public void touch(String chatId, String title, String type, Instant now) {
    chats.merge(chatId, new ChatInfo(chatId, title, type, now, now),
        (old, n) -> new ChatInfo(chatId, title != null ? title : old.title(),
            type != null ? type : old.type(), old.firstSeen(), now));
  }

  @Override
  public Optional<ChatInfo> find(String chatId) {
    return Optional.ofNullable(chats.get(chatId));
  }

  @Override
  public List<ChatInfo> all() {
    return new ArrayList<>(chats.values());
  }
}
