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
      return doSend(sender, chatId, html, keyboard, replyTo);
    } catch (TelegramApiException e) {
      if (EditorLinks.hasLoginButtons(keyboard)) {
        try {
          Message sent = doSend(sender, chatId, html, EditorLinks.withoutLoginButtons(keyboard),
              replyTo);
          EditorLinks.disable(e.getMessage());
          return sent;
        } catch (TelegramApiException retry) {
          e = retry;
        }
      }
      LOGGER.warn("Could not send message to {}: {}", chatId, e.getMessage());
      return null;
    }
  }

  private static Message doSend(AbsSender sender, String chatId, String html,
                                InlineKeyboardMarkup keyboard, Integer replyTo)
      throws TelegramApiException {
    return sender.execute(SendMessage.builder().chatId(chatId)
        .text(Html.truncate(html, MAX_TEXT)).parseMode(ParseMode.HTML)
        .disableWebPagePreview(true).replyMarkup(keyboard).replyToMessageId(replyTo)
        .allowSendingWithoutReply(true).build());
  }

  public static Message send(AbsSender sender, String chatId, String html) {
    return send(sender, chatId, html, null, null);
  }

  public static void edit(AbsSender sender, String chatId, Integer messageId, String html,
                          InlineKeyboardMarkup keyboard) {
    try {
      try {
        doEdit(sender, chatId, messageId, html, keyboard);
      } catch (TelegramApiException e) {
        if (!EditorLinks.hasLoginButtons(keyboard) || notModified(e)) {
          throw e;
        }
        doEdit(sender, chatId, messageId, html, EditorLinks.withoutLoginButtons(keyboard));
        EditorLinks.disable(e.getMessage());
      }
    } catch (TelegramApiException e) {
      if (e.getMessage() == null || !e.getMessage().contains("message is not modified")) {
        LOGGER.warn("Could not edit message {} in {}: {}", messageId, chatId, e.getMessage());
      }
    }
  }

  private static void doEdit(AbsSender sender, String chatId, Integer messageId, String html,
                             InlineKeyboardMarkup keyboard) throws TelegramApiException {
    sender.execute(EditMessageText.builder().chatId(chatId).messageId(messageId)
        .text(Html.truncate(html, MAX_TEXT)).parseMode(ParseMode.HTML)
        .disableWebPagePreview(true).replyMarkup(keyboard).build());
  }

  private static boolean notModified(TelegramApiException e) {
    return e.getMessage() != null && e.getMessage().contains("message is not modified");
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
