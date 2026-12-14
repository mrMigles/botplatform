package ru.holyway.botplatform.scripting.engine.js;

/**
 * Button data starting with "bp:" belongs to the bot's own menus (delete script, clear chat...).
 * A script must not make such buttons: an administrator pressing one would act with their rights.
 */
public final class ReservedCallbacks {

  private ReservedCallbacks() {
  }

  public static void check(String data) {
    if (data != null && (data.startsWith("bp:") || data.startsWith("script:"))) {
      throw new IllegalArgumentException("Данные кнопки не могут начинаться с «bp:» или "
          + "«script:» — это служебные кнопки бота");
    }
  }
}
