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

  public Keyboard url(String text, String url) {
    row.add(InlineKeyboardButton.builder().text(text).url(url).build());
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
