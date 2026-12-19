package ru.holyway.botplatform.telegram.ui;

import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Fluent inline keyboard builder. */
public final class Keyboard {

  private final List<List<InlineKeyboardButton>> rows = new ArrayList<>();
  private List<InlineKeyboardButton> row = new ArrayList<>();

  public static Keyboard create() {
    return new Keyboard();
  }

  public Keyboard button(String text, String data) {
    if (data.getBytes(StandardCharsets.UTF_8).length > 64) {
      throw new IllegalArgumentException("Callback data too long: " + data);
    }
    row.add(InlineKeyboardButton.builder().text(text).callbackData(data).build());
    return this;
  }

  /** Desktop rejects an empty url and puts it first in the draft. Encode the whole
   * command there so the script starts with /js and never invokes inline mode. */
  public static String draftUrl(String command) {
    return "https://t.me/share/url?url=" + java.net.URLEncoder.encode(command, StandardCharsets.UTF_8)
        .replace("+", "%20");
  }

  public Keyboard share(String url) {
    return url("📤 Поделиться", url);
  }

  public Keyboard url(String text, String url) {
    row.add(InlineKeyboardButton.builder().text(text).url(url).build());
    return this;
  }

  /**
   * "Open in the web editor": a Telegram login button when available (one tap, already signed
   * in), otherwise a callback that sends a one-time link.
   */
  public Keyboard editor(String text, String chatId, String scriptId) {
    String url = EditorLinks.loginUrl(chatId, scriptId);
    if (url == null) {
      return button(text, EditorLinks.fallbackData(scriptId));
    }
    row.add(InlineKeyboardButton.builder().text(text)
        .loginUrl(org.telegram.telegrambots.meta.api.objects.LoginUrl.builder().url(url).build())
        .build());
    return this;
  }

  public Keyboard row() {
    if (!row.isEmpty()) {
      rows.add(row);
      row = new ArrayList<>();
    }
    return this;
  }

  public InlineKeyboardMarkup build() {
    row();
    return InlineKeyboardMarkup.builder().keyboard(new ArrayList<>(rows)).build();
  }

  public boolean isEmpty() {
    return rows.isEmpty() && row.isEmpty();
  }
}
