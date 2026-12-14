package ru.holyway.botplatform.storage;

import java.time.Instant;

public record ChatInfo(String chatId, String title, String type, Instant firstSeen,
                       Instant lastSeen) {

  public String displayName() {
    return title == null || title.isBlank() ? chatId : title;
  }
}
