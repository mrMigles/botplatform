package ru.holyway.botplatform.storage;

import java.time.Instant;

/**
 * Aggregated counters of one (hour, chat, script) bucket. Special script ids:
 * {@link #MESSAGES} counts incoming updates, {@link #AI} counts AI agent runs.
 */
public record StatDelta(Instant hour, String chatId, String scriptId, long executions,
                        long errors, long totalMillis, long maxMillis) {

  public static final String MESSAGES = "_messages";
  public static final String AI = "_ai";
}
