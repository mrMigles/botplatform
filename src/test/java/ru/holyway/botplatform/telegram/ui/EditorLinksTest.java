package ru.holyway.botplatform.telegram.ui;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class EditorLinksTest {

  @AfterEach
  void reset() {
    EditorLinks.configure(null, false);
  }

  static InlineKeyboardButton first(SendMessage m) {
    return m.getReplyMarkup() instanceof InlineKeyboardMarkup k ? k.getKeyboard().get(0).get(0)
        : null;
  }

  static InlineKeyboardButton first(InlineKeyboardMarkup k) {
    return k.getKeyboard().get(0).get(0);
  }

  @Test
  void loginButtonsNeedHttps() {
    EditorLinks.configure("http://localhost:8080", true);
    assertFalse(EditorLinks.loginButtons());
    assertEquals("bp:web:s:abc",
        first(Keyboard.create().editor("e", "-100", "abc").build()).getCallbackData());
  }

  @Test
  void loginButtonCarriesChatAndScript() {
    EditorLinks.configure("https://bot.example.com", true);
    assertEquals("https://bot.example.com/tg-login?chat=-100&script=abc",
        first(Keyboard.create().editor("e", "-100", "abc").build()).getLoginUrl().getUrl());
  }

  @Test
  void rejectedLoginButtonFallsBackToCallbackForGood() throws Exception {
    EditorLinks.configure("https://bot.example.com", true);
    AbsSender sender = mock(AbsSender.class);
    when(sender.execute(any(SendMessage.class))).thenAnswer(inv -> {
      SendMessage m = inv.getArgument(0);
      if (first(m) != null && first(m).getLoginUrl() != null) {
        throw new TelegramApiRequestException("[400] Bad Request: BOT_DOMAIN_INVALID");
      }
      return new Message();
    });
    Message result = Telegram.send(sender, "-100", "list",
        Keyboard.create().editor("🛠", "-100", "abc").build(), null);
    assertNotNull(result);
    ArgumentCaptor<SendMessage> sent = ArgumentCaptor.forClass(SendMessage.class);
    verify(sender, times(2)).execute(sent.capture());
    List<SendMessage> calls = sent.getAllValues();
    assertEquals("bp:web:s:abc", first(calls.get(1)).getCallbackData());
    assertFalse(EditorLinks.loginButtons());
    // later keyboards are built without login buttons at all
    assertEquals("bp:web:c",
        first(Keyboard.create().editor("e", "-100", null).build()).getCallbackData());
  }
}
