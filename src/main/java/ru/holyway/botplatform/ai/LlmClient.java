package ru.holyway.botplatform.ai;

import java.util.List;

/** Minimal chat completion abstraction, so the model/provider is pure configuration. */
public interface LlmClient {

  record Turn(String role, String content) {
    public static Turn user(String content) {
      return new Turn("user", content);
    }

    public static Turn assistant(String content) {
      return new Turn("assistant", content);
    }
  }

  /** Token accounting of one call; cost is in USD when the provider reports it, else 0. */
  record Usage(long inputTokens, long outputTokens, double costUsd) {
    public static final Usage NONE = new Usage(0, 0, 0);
  }

  record Completion(String text, Usage usage) {
  }

  /** @return the model's text answer */
  String complete(String system, List<Turn> conversation) throws Exception;

  /** The answer with token usage; providers that report usage override this. */
  default Completion completeWithUsage(String system, List<Turn> conversation) throws Exception {
    return new Completion(complete(system, conversation), Usage.NONE);
  }

  /** Human readable provider/model, for logs and /stats. */
  String describe();
}
