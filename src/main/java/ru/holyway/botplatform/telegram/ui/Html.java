package ru.holyway.botplatform.telegram.ui;

public final class Html {

  private Html() {
  }

  public static String escape(String text) {
    if (text == null) {
      return "";
    }
    return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
  }

  /** Truncates keeping room for the suffix; Telegram limits messages to 4096 characters. */
  public static String truncate(String text, int max) {
    if (text == null || text.length() <= max) {
      return text;
    }
    return text.substring(0, Math.max(0, max - 1)) + "…";
  }

  public static String code(String text) {
    return "<code>" + escape(text) + "</code>";
  }

  public static String pre(String text, String language) {
    return "<pre><code class=\"language-" + language + "\">" + escape(text) + "</code></pre>";
  }

  public static String bold(String text) {
    return "<b>" + escape(text) + "</b>";
  }
}
