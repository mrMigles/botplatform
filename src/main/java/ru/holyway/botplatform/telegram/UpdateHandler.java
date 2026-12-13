package ru.holyway.botplatform.telegram;

import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.bots.AbsSender;

/** Processes one update on a worker thread (all updates of one chat are processed in order). */
public interface UpdateHandler {

  void handle(Update update, AbsSender sender);
}
