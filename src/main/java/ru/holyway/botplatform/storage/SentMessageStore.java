package ru.holyway.botplatform.storage;

import java.util.Optional;

/** Which script sent a bot message: powers "/who" in reply to a bot message. */
public interface SentMessageStore {

  void record(String chatId, long messageId, String scriptId);

  Optional<String> scriptFor(String chatId, long messageId);
}
