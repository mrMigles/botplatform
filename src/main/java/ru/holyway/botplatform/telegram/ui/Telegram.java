package ru.holyway.botplatform.telegram.ui;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.ParseMode;
import org.telegram.telegrambots.meta.api.methods.send.SendDocument;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.InputFile;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

/** Small helpers around the Telegram API for the bot's own UI (HTML formatted). */
public final class Telegram {

  private static final Logger LOGGER = LoggerFactory.getLogger(Telegram.class);
  public static final int MAX_TEXT = 4000;

  private Telegram() {
  }

  public static Message send(AbsSender sender, String chatId, String html,
                             InlineKeyboardMarkup keyboard, Integer replyTo) {
    try {
      return sender.execute(SendMessage.builder().chatId(chatId)
          .text(Html.truncate(html, MAX_TEXT)).parseMode(ParseMode.HTML)
          .disableWebPagePreview(true).replyMarkup(keyboard).replyToMessageId(replyTo)
          .allowSendingWithoutReply(true).build());
    } catch (TelegramApiException e) {
      LOGGER.warn("Could not send message to {}: {}", chatId, e.getMessage());
      return null;
    }
  }

  public static Message send(AbsSender sender, String chatId, String html) {
    return send(sender, chatId, html, null, null);
  }

  public static void edit(AbsSender sender, String chatId, Integer messageId, String html,
                          InlineKeyboardMarkup keyboard) {
    try {
      sender.execute(EditMessageText.builder().chatId(chatId).messageId(messageId)
          .text(Html.truncate(html, MAX_TEXT)).parseMode(ParseMode.HTML)
          .disableWebPagePreview(true).replyMarkup(keyboard).build());
    } catch (TelegramApiException e) {
      if (e.getMessage() == null || !e.getMessage().contains("message is not modified")) {
        LOGGER.warn("Could not edit message {} in {}: {}", messageId, chatId, e.getMessage());
      }
    }
  }

  public static void delete(AbsSender sender, String chatId, Integer messageId) {
    try {
      sender.execute(DeleteMessage.builder().chatId(chatId).messageId(messageId).build());
    } catch (TelegramApiException e) {
      LOGGER.debug("Could not delete message {} in {}: {}", messageId, chatId, e.getMessage());
    }
  }

  public static void answer(AbsSender sender, String callbackId, String text, boolean alert) {
    try {
      sender.execute(AnswerCallbackQuery.builder().callbackQueryId(callbackId).text(text)
          .showAlert(alert).build());
    } catch (TelegramApiException e) {
      LOGGER.debug("Could not answer callback: {}", e.getMessage());
    }
  }

  public static void sendDocument(AbsSender sender, String chatId, String fileName,
                                  String content, String caption) {
    try {
      sender.execute(SendDocument.builder().chatId(chatId)
          .document(new InputFile(new ByteArrayInputStream(
              content.getBytes(StandardCharsets.UTF_8)), fileName))
          .caption(caption).build());
    } catch (TelegramApiException e) {
      LOGGER.warn("Could not send document to {}: {}", chatId, e.getMessage());
    }
  }
}
