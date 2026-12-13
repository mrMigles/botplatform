package ru.holyway.botplatform.command;

import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.bots.AbsSender;

/** Handles presses of the bot's own UI buttons (callback data "bp:<prefix>:..."). */
public interface CallbackHandler {

  /** Prefixes (second segment of the callback data) handled by this handler. */
  java.util.Set<String> prefixes();

  void handle(CallbackQuery query, Message message, String[] parts, AbsSender sender)
      throws Exception;
}
