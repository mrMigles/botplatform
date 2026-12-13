package ru.holyway.botplatform.storage;

import java.time.Instant;

public record AiRequest(String id, String chatId, long userId, String prompt, String status,
                        String feature, String details, int iterations, Instant createdAt,
                        Instant finishedAt) {

  public static final String RUNNING = "running";
  public static final String DONE = "done";
  public static final String FAILED = "failed";
  public static final String REJECTED = "rejected";

  public AiRequest finish(String newStatus, String newFeature, String newDetails,
                          int newIterations, Instant at) {
    return new AiRequest(id, chatId, userId, prompt, newStatus, newFeature, newDetails,
        newIterations, createdAt, at);
  }
}
