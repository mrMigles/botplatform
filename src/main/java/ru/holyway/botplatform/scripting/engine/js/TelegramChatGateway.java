package ru.holyway.botplatform.scripting.engine.js;

import org.apache.commons.lang3.StringUtils;
import org.telegram.telegrambots.bots.DefaultAbsSender;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.send.SendChatAction;
import org.telegram.telegrambots.meta.api.methods.GetFile;
import org.telegram.telegrambots.meta.api.methods.ForwardMessage;
import org.telegram.telegrambots.meta.api.methods.groupadministration.SetChatTitle;
import org.telegram.telegrambots.meta.api.methods.pinnedmessages.PinChatMessage;
import org.telegram.telegrambots.meta.api.methods.send.*;
import org.telegram.telegrambots.meta.api.methods.stickers.GetStickerSet;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.File;
import org.telegram.telegrambots.meta.api.objects.InputFile;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.stickers.Sticker;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import ru.holyway.botplatform.scripting.media.MediaConverter;

import java.io.ByteArrayInputStream;
import java.io.InputStream;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

public class TelegramChatGateway implements ChatGateway {

  private final AbsSender sender;
  private final MediaConverter converter;

  @Override
  public Runnable startTyping(String chatId) {
    return startTyping(chatId, CompletableFuture.delayedExecutor(4, TimeUnit.SECONDS));
  }

  Runnable startTyping(String chatId, Executor delay) {
    // Telegram expires typing after five seconds. Never queue overlapping requests or
    // block the chat worker on a cosmetic operation. Stop on failure (including 429).
    class Indicator implements Runnable {
      private boolean stopped;

      @Override
      public synchronized void run() {
        if (stopped) return;
        try {
          sender.executeAsync(SendChatAction.builder().chatId(chatId).action("typing").build())
              .thenAcceptAsync(ok -> {
                if (Boolean.TRUE.equals(ok)) run();
              }, delay);
        } catch (Exception ignored) {
          // A failed status update must not suppress the reply.
        }
      }

      synchronized void stop() {
        stopped = true;
      }
    }
    Indicator indicator = new Indicator();
    indicator.run();
    return indicator::stop;
  }

  public TelegramChatGateway(AbsSender sender) {
    this(sender, null);
  }

  public TelegramChatGateway(AbsSender sender, MediaConverter converter) {
    this.sender = sender;
    this.converter = converter;
  }

  static InlineKeyboardMarkup keyboard(SendOptions o) {
    if (o.buttons() == null || o.buttons().isEmpty()) {
      return null;
    }
    List<List<InlineKeyboardButton>> rows = new ArrayList<>();
    for (List<Button> row : o.buttons()) {
      List<InlineKeyboardButton> buttons = new ArrayList<>();
      for (Button b : row) {
        InlineKeyboardButton button = InlineKeyboardButton.builder().text(b.text()).build();
        if (b.url() != null) {
          button.setUrl(b.url());
        } else {
          String data = b.data() == null ? b.text() : b.data();
          ReservedCallbacks.check(data);
          button.setCallbackData(data);
        }
        buttons.add(button);
      }
      rows.add(buttons);
    }
    return InlineKeyboardMarkup.builder().keyboard(rows).build();
  }

  @Override
  public int send(String chatId, String text, SendOptions o) throws TelegramApiException {
    if (text == null || text.isBlank()) {
      throw new IllegalArgumentException("Нельзя отправить пустое сообщение");
    }
    return sender.execute(SendMessage.builder().chatId(chatId).text(text).parseMode(o.parseMode())
        .replyMarkup(keyboard(o)).replyToMessageId(o.replyTo()).allowSendingWithoutReply(true)
        .disableNotification(o.silent()).disableWebPagePreview(!o.preview()).build())
        .getMessageId();
  }

  @Override
  public int sendMedia(String kind, String chatId, String url, String caption, SendOptions o)
      throws TelegramApiException {
    return send(kind, chatId, new InputFile(url), caption, o);
  }

  @Override
  public int sendFile(String kind, String chatId, byte[] data, String fileName, String caption,
                      SendOptions o) throws TelegramApiException {
    return send(kind, chatId, new InputFile(new ByteArrayInputStream(data), fileName), caption, o);
  }

  private int send(String kind, String chatId, InputFile file, String caption, SendOptions o)
      throws TelegramApiException {
    String text = StringUtils.isEmpty(caption) ? null : caption;
    return switch (kind) {
      case "photo" -> sender.execute(SendPhoto.builder().chatId(chatId).photo(file).caption(text)
          .parseMode(o.parseMode()).replyMarkup(keyboard(o)).replyToMessageId(o.replyTo())
          .allowSendingWithoutReply(true).disableNotification(o.silent()).build()).getMessageId();
      case "video" -> sender.execute(SendVideo.builder().chatId(chatId).video(file).caption(text)
          .parseMode(o.parseMode()).replyMarkup(keyboard(o)).replyToMessageId(o.replyTo())
          .allowSendingWithoutReply(true).disableNotification(o.silent()).build()).getMessageId();
      case "animation" -> sender.execute(SendAnimation.builder().chatId(chatId).animation(file)
          .caption(text).parseMode(o.parseMode()).replyMarkup(keyboard(o))
          .replyToMessageId(o.replyTo()).allowSendingWithoutReply(true)
          .disableNotification(o.silent()).build()).getMessageId();
      case "document" -> sender.execute(SendDocument.builder().chatId(chatId).document(file)
          .caption(text).parseMode(o.parseMode()).replyMarkup(keyboard(o))
          .replyToMessageId(o.replyTo()).allowSendingWithoutReply(true)
          .disableNotification(o.silent()).build()).getMessageId();
      case "audio" -> sender.execute(SendAudio.builder().chatId(chatId).audio(file).caption(text)
          .parseMode(o.parseMode()).replyMarkup(keyboard(o)).replyToMessageId(o.replyTo())
          .allowSendingWithoutReply(true).disableNotification(o.silent()).build()).getMessageId();
      case "voice" -> sender.execute(SendVoice.builder().chatId(chatId).voice(file).caption(text)
          .parseMode(o.parseMode()).replyMarkup(keyboard(o)).replyToMessageId(o.replyTo())
          .allowSendingWithoutReply(true).disableNotification(o.silent()).build()).getMessageId();
      default -> throw new IllegalArgumentException("Неизвестный тип медиа: " + kind);
    };
  }

  @Override
  public byte[] download(String fileId, long maxBytes) throws Exception {
    File file = sender.execute(GetFile.builder().fileId(fileId).build());
    if (file.getFileSize() != null && file.getFileSize() > maxBytes) {
      throw new IllegalArgumentException("Файл больше " + maxBytes / (1024 * 1024) + " МБ");
    }
    if (!(sender instanceof DefaultAbsSender bot)) {
      throw new IllegalStateException("Скачивание файлов недоступно");
    }
    try (InputStream in = bot.downloadFileAsStream(file)) {
      byte[] data = in.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, maxBytes + 1));
      if (data.length > maxBytes) {
        throw new IllegalArgumentException("Файл больше " + maxBytes / (1024 * 1024) + " МБ");
      }
      return data;
    }
  }

  @Override
  public MediaConverter.Result convert(byte[] data, String target) throws Exception {
    if (converter == null) {
      throw new IllegalStateException("Конвертация аудио недоступна");
    }
    return converter.convert(data, target);
  }

  @Override
  public int sendSticker(String chatId, String fileId, SendOptions o) throws TelegramApiException {
    return sender.execute(SendSticker.builder().chatId(chatId).sticker(new InputFile(fileId))
        .replyMarkup(keyboard(o)).replyToMessageId(o.replyTo()).allowSendingWithoutReply(true)
        .disableNotification(o.silent()).build()).getMessageId();
  }

  @Override
  public int sendRandomSticker(String chatId, String set, String emoji, SendOptions o)
      throws TelegramApiException {
    List<Sticker> stickers = sender.execute(GetStickerSet.builder().name(set).build())
        .getStickers();
    List<Sticker> candidates = StringUtils.isEmpty(emoji) ? stickers : stickers.stream()
        .filter(s -> StringUtils.startsWith(s.getEmoji(), emoji)).toList();
    if (candidates.isEmpty()) {
      throw new IllegalArgumentException("В наборе " + set + " нет стикеров " + emoji);
    }
    Sticker sticker = candidates.get(ThreadLocalRandom.current().nextInt(candidates.size()));
    return sendSticker(chatId, sticker.getFileId(), o);
  }

  @Override
  public int sendDice(String chatId, String emoji, SendOptions o) throws TelegramApiException {
    return sender.execute(SendDice.builder().chatId(chatId).emoji(emoji)
        .replyToMessageId(o.replyTo()).allowSendingWithoutReply(true).build()).getMessageId();
  }

  @Override
  public void edit(String chatId, int messageId, String text, SendOptions o)
      throws TelegramApiException {
    try {
      sender.execute(EditMessageText.builder().chatId(chatId).messageId(messageId).text(text)
          .parseMode(o.parseMode()).replyMarkup(keyboard(o)).disableWebPagePreview(!o.preview())
          .build());
    } catch (TelegramApiException e) {
      if (e.getMessage() == null || !e.getMessage().contains("message is not modified")) {
        throw e;
      }
    }
  }

  @Override
  public void delete(String chatId, int messageId) throws TelegramApiException {
    sender.execute(DeleteMessage.builder().chatId(chatId).messageId(messageId).build());
  }

  @Override
  public int forward(String toChatId, String fromChatId, int messageId)
      throws TelegramApiException {
    return sender.execute(ForwardMessage.builder().chatId(toChatId).fromChatId(fromChatId)
        .messageId(messageId).build()).getMessageId();
  }

  @Override
  public void pin(String chatId, int messageId) throws TelegramApiException {
    sender.execute(PinChatMessage.builder().chatId(chatId).messageId(messageId).build());
  }

  @Override
  public void setTitle(String chatId, String title) throws TelegramApiException {
    sender.execute(SetChatTitle.builder().chatId(chatId).title(title).build());
  }

  @Override
  public void answerCallback(String callbackId, String text, boolean alert)
      throws TelegramApiException {
    sender.execute(AnswerCallbackQuery.builder().callbackQueryId(callbackId)
        .text(StringUtils.isEmpty(text) ? null : text).showAlert(alert).build());
  }
}
