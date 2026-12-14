package ru.holyway.botplatform.storage;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface ChatInfoStore {

  void touch(String chatId, String title, String type, Instant now);

  Optional<ChatInfo> find(String chatId);

  List<ChatInfo> all();
}
