package ru.holyway.botplatform.runtime;

import ru.holyway.botplatform.storage.SentMessageStore;

/**
 * Remembers which script sent which bot message. The runtime marks the executing script on the
 * worker thread; the engines report message ids right after sending.
 */
public final class SentMessages {

  private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();
  private static volatile SentMessageStore store;

  private SentMessages() {
  }

  public static void install(SentMessageStore value) {
    store = value;
  }

  public static SentMessageStore store() {
    return store;
  }

  /** @return the previous marker, to restore in finally */
  static String begin(String scriptId) {
    String previous = CURRENT.get();
    CURRENT.set(scriptId);
    return previous;
  }

  static void end(String previous) {
    if (previous == null) {
      CURRENT.remove();
    } else {
      CURRENT.set(previous);
    }
  }

  /** Called by the engines after a send; returns the id for chaining. */
  public static int sent(String chatId, int messageId) {
    record(chatId, messageId);
    return messageId;
  }

  /** Whether a script (not a command, not a person) sent this message. */
  public static boolean sentByScript(String chatId, long messageId) {
    SentMessageStore target = store;
    try {
      return target != null && target.scriptFor(chatId, messageId).isPresent();
    } catch (RuntimeException e) {
      return false;
    }
  }

  public static void record(String chatId, long messageId) {
    String scriptId = CURRENT.get();
    SentMessageStore target = store;
    if (scriptId == null || target == null || chatId == null || messageId <= 0) {
      return;
    }
    try {
      target.record(chatId, messageId, scriptId);
    } catch (RuntimeException ignored) {
      // bookkeeping must never break a script
    }
  }
}
