package ru.holyway.botplatform.storage;

import java.time.Instant;

public record ScriptError(String chatId, String scriptId, String scriptTitle, String message,
                          Instant at) {
}
