package ru.holyway.botplatform.telegram;

import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.bots.AbsSender;

/**
 * An incoming message (or the message a pressed button belongs to) together with the sender
 * used to answer it.
 */
public class TelegramMessageEntity {

  private final Message message;
  private final CallbackQuery callbackQuery;
  private final AbsSender sender;
  private volatile boolean callbackAnswered;

  public TelegramMessageEntity(Message message, CallbackQuery callbackQuery, AbsSender sender) {
    this.message = normalize(message);
    this.callbackQuery = callbackQuery;
    this.sender = sender;
  }

  /**
   * Scripts treat a media caption as the message text (photo with "/cmd" caption works like a
   * text command). Used to be done with a cglib proxy around every message.
   */
  static Message normalize(Message message) {
    if (message == null) {
      return null;
    }
    if ((message.getText() == null || message.getText().isBlank())
        && message.getCaption() != null && !message.getCaption().isBlank()) {
      message.setText(message.getCaption());
    }
    if (message.getReplyToMessage() != null && message.getReplyToMessage() != message) {
      normalize(message.getReplyToMessage());
    }
    return message;
  }

  public String getText() {
    return message.getText();
  }

  public String getChatId() {
    return String.valueOf(message.getChatId());
  }

  public Message getMessage() {
    return message;
  }

  public CallbackQuery getCallbackQuery() {
    return callbackQuery;
  }

  public AbsSender getSender() {
    return sender;
  }

  /** Set by scripts that answered the button press themselves (v2 {@code q.answer()}). */
  public void markCallbackAnswered() {
    this.callbackAnswered = true;
  }

  public boolean isCallbackAnswered() {
    return callbackAnswered;
  }
}
