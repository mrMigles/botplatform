package ru.holyway.botplatform.scripting.engine.js;

import java.util.List;

/**
 * Everything a v2 script can do in Telegram. The production implementation talks to the Bot
 * API; the AI agent's test harness records the calls instead.
 */
public interface ChatGateway {

  record Button(String text, String data, String url) {
  }

  /** @param parseMode null, HTML, Markdown or MarkdownV2 */
  record SendOptions(String parseMode, List<List<Button>> buttons, Integer replyTo,
                     boolean silent, boolean preview) {

    public static SendOptions none() {
      return new SendOptions(null, List.of(), null, false, true);
    }
  }

  int send(String chatId, String text, SendOptions options) throws Exception;

  /** kind: photo, video, animation, document, audio. */
  int sendMedia(String kind, String chatId, String url, String caption, SendOptions options)
      throws Exception;

  int sendSticker(String chatId, String fileId, SendOptions options) throws Exception;

  int sendRandomSticker(String chatId, String set, String emoji, SendOptions options)
      throws Exception;

  int sendDice(String chatId, String emoji, SendOptions options) throws Exception;

  void edit(String chatId, int messageId, String text, SendOptions options) throws Exception;

  void delete(String chatId, int messageId) throws Exception;

  int forward(String toChatId, String fromChatId, int messageId) throws Exception;

  void pin(String chatId, int messageId) throws Exception;

  void setTitle(String chatId, String title) throws Exception;

  void answerCallback(String callbackId, String text, boolean alert) throws Exception;
}
