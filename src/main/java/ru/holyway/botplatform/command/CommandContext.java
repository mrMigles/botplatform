package ru.holyway.botplatform.command;

import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.bots.AbsSender;
import ru.holyway.botplatform.telegram.TelegramMessageEntity;
import ru.holyway.botplatform.telegram.ui.Telegram;

/** A parsed command addressed to the bot. */
public record CommandContext(TelegramMessageEntity entity, String name, String args) {

  public AbsSender sender() {
    return entity.getSender();
  }

  public Message message() {
    return entity.getMessage();
  }

  public String chatId() {
    return entity.getChatId();
  }

  public long userId() {
    return message().getFrom() != null ? message().getFrom().getId() : 0;
  }

  public boolean isPrivate() {
    return message().getChat() != null && message().getChat().isUserChat();
  }

  public Message replyTo() {
    return message().getReplyToMessage();
  }

  public Message reply(String html) {
    return Telegram.send(sender(), chatId(), html, null, message().getMessageId());
  }

  public Message reply(String html, InlineKeyboardMarkup keyboard) {
    return Telegram.send(sender(), chatId(), html, keyboard, message().getMessageId());
  }

  public Message send(String html, InlineKeyboardMarkup keyboard) {
    return Telegram.send(sender(), chatId(), html, keyboard, null);
  }
}
