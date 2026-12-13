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

  /** @return the model's text answer */
  String complete(String system, List<Turn> conversation) throws Exception;

  /** Human readable provider/model, for logs and /stats. */
  String describe();
}
