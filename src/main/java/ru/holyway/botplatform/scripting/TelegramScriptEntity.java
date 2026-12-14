package ru.holyway.botplatform.scripting;

import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;

import java.util.function.Consumer;
import java.util.function.Function;

/**
 * {@code telegram.send(chatId, text)} - sends a message to another chat. Documented in /script
 * since the beginning but the methods used to be private, so the feature never worked. The
 * script owner must be a member of the target chat.
 */
public class TelegramScriptEntity {

  public TelegramScriptEntity() {
  }

  public Consumer<ScriptContext> send(String chatId, String text) {
    return s -> sendInternal(s, chatId, text);
  }

  public Consumer<ScriptContext> send(Long chatId, String text) {
    return s -> sendInternal(s, String.valueOf(chatId), text);
  }

  public Consumer<ScriptContext> send(Long chatId, Function<ScriptContext, String> supplierText) {
    return s -> sendInternal(s, String.valueOf(chatId), supplierText.apply(s));
  }

  public Consumer<ScriptContext> send(String chatId, Function<ScriptContext, String> supplierText) {
    return s -> sendInternal(s, chatId, supplierText.apply(s));
  }

  public Consumer<ScriptContext> send(Function<ScriptContext, String> chatId,
                                      Function<ScriptContext, String> supplierText) {
    return s -> sendInternal(s, chatId.apply(s), supplierText.apply(s));
  }

  private static void sendInternal(ScriptContext s, String chatId, String text) {
    s.checkChatAccess(chatId, false);
    try {
      s.sender().execute(SendMessage.builder().text(text).chatId(chatId).build());
    } catch (TelegramApiException e) {
      throw new RuntimeException(e);
    }
  }
}
