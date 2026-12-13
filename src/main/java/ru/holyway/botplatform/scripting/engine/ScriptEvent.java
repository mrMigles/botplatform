package ru.holyway.botplatform.scripting.engine;

import ru.holyway.botplatform.telegram.TelegramMessageEntity;

/** Something a script can react to: a message, a button press or a scheduled tick. */
public record ScriptEvent(Kind kind, String chatId, TelegramMessageEntity entity) {

  public enum Kind {
    MESSAGE, CALLBACK, SCHEDULE
  }
}
