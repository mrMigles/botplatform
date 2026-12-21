package ru.holyway.botplatform.scripting.engine.js;

import ru.holyway.botplatform.scripting.media.MediaConverter;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Fake Telegram used to test scripts without touching a real chat. */
public class RecordingChatGateway implements ChatGateway {

  /** One recorded call. {@code text} holds text, caption, file id, emoji or title. */
  public record Action(String type, String chatId, String text, Integer messageId,
                       SendOptions options) {

    public String describe() {
      StringBuilder s = new StringBuilder(type);
      if (messageId != null) {
        s.append(" #").append(messageId);
      }
      if (text != null && !text.isEmpty()) {
        s.append(": ").append(text);
      }
      if (options != null && options.buttons() != null && !options.buttons().isEmpty()) {
        s.append(" [buttons: ").append(options.buttons().stream().flatMap(List::stream)
            .map(b -> b.text() + (b.data() != null ? "=" + b.data() : "")).toList()).append(']');
      }
      if (options != null && options.replyTo() != null) {
        s.append(" (reply to #").append(options.replyTo()).append(')');
      }
      return s.toString();
    }
  }

  private final List<Action> actions = Collections.synchronizedList(new ArrayList<>());
  private final AtomicInteger ids = new AtomicInteger(1000);

  @Override
  public Runnable startTyping(String chatId) {
    record("typing", chatId, null, null, null);
    return () -> {};
  }

  public List<Action> actions() {
    return List.copyOf(actions);
  }

  private int record(String type, String chatId, String text, Integer messageId,
                     SendOptions options) {
    actions.add(new Action(type, chatId, text, messageId, options));
    return ids.incrementAndGet();
  }

  @Override
  public int send(String chatId, String text, SendOptions options) {
    if (text == null || text.isBlank()) {
      throw new IllegalArgumentException("Нельзя отправить пустое сообщение");
    }
    return record("send", chatId, text, null, options);
  }

  @Override
  public int sendMedia(String kind, String chatId, String url, String caption,
                       SendOptions options) {
    return record("send_" + kind, chatId, url + (caption == null || caption.isEmpty() ? "" : " | " + caption),
        null, options);
  }

  @Override
  public int sendFile(String kind, String chatId, byte[] data, String fileName, String caption,
                      SendOptions options) {
    return record("send_" + kind, chatId, fileName + " (" + data.length + " bytes)"
        + (caption == null || caption.isEmpty() ? "" : " | " + caption), null, options);
  }

  /** Test files: the bytes are a marker with the file id, nothing is downloaded. */
  @Override
  public byte[] download(String fileId, long maxBytes) {
    return ("FAKE-FILE:" + fileId).getBytes(StandardCharsets.UTF_8);
  }

  /** Test conversion: no ffmpeg, a marker of the requested format wrapping the input. */
  @Override
  public MediaConverter.Result convert(byte[] data, String target) throws Exception {
    String kind = MediaConverter.normalizeTarget(target);
    byte[] out = ("FAKE-" + kind.toUpperCase() + ":" + data.length).getBytes(StandardCharsets.UTF_8);
    return kind.equals("voice") ? new MediaConverter.Result(out, "ogg", "audio/ogg")
        : new MediaConverter.Result(out, "mp3", "audio/mpeg");
  }

  @Override
  public int sendSticker(String chatId, String fileId, SendOptions options) {
    return record("sticker", chatId, fileId, null, options);
  }

  @Override
  public int sendRandomSticker(String chatId, String set, String emoji, SendOptions options) {
    return record("sticker_from_set", chatId, set + (emoji.isEmpty() ? "" : " " + emoji), null,
        options);
  }

  @Override
  public int sendDice(String chatId, String emoji, SendOptions options) {
    return record("dice", chatId, emoji, null, options);
  }

  @Override
  public void edit(String chatId, int messageId, String text, SendOptions options) {
    record("edit", chatId, text, messageId, options);
  }

  @Override
  public void delete(String chatId, int messageId) {
    record("delete", chatId, null, messageId, null);
  }

  @Override
  public int forward(String toChatId, String fromChatId, int messageId) {
    return record("forward", toChatId, "from " + fromChatId, messageId, null);
  }

  @Override
  public void pin(String chatId, int messageId) {
    record("pin", chatId, null, messageId, null);
  }

  @Override
  public void setTitle(String chatId, String title) {
    record("set_title", chatId, title, null, null);
  }

  @Override
  public void answerCallback(String callbackId, String text, boolean alert) {
    record("answer_callback", null, text, null, null);
  }
}
