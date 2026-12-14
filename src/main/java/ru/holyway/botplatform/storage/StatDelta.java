package ru.holyway.botplatform.storage;

import java.time.Instant;

/**
 * Aggregated counters of one (hour, chat, script) bucket. Special script ids:
 * {@link #MESSAGES} counts incoming updates, {@link #AI} counts AI agent runs, {@link #TOKENS}
 * accounts LLM usage: executions = input tokens, errors = output tokens, totalMillis = cost in
 * millionths of a USD. Every id starting with "_" is a counter, not a script.
 */
public record StatDelta(Instant hour, String chatId, String scriptId, long executions,
                        long errors, long totalMillis, long maxMillis) {

  public static final String MESSAGES = "_messages";
  public static final String AI = "_ai";
  public static final String TOKENS = "_tokens";

  public boolean special() {
    return scriptId.startsWith("_");
  }
}
