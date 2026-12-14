package ru.holyway.botplatform.telegram.ui;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * "Open in editor" buttons. With a public https address they are Telegram login buttons
 * (login_url): one tap opens the editor already signed in as the tapping user, in groups too.
 * That needs the bot's domain set in @BotFather (/setdomain); when Telegram rejects such a
 * button the bot falls back to callback buttons that deliver a one-time link privately.
 */
public final class EditorLinks {

  private static final Logger LOGGER = LoggerFactory.getLogger(EditorLinks.class);
  private static final Pattern SCRIPT = Pattern.compile("[?&]script=([A-Za-z0-9]{1,20})");

  private static volatile String baseUrl;
  private static volatile boolean loginButtons;

  private EditorLinks() {
  }

  /** @param base public https address of the web editor, null when the editor is off */
  public static void configure(String base, boolean useLoginButtons) {
    baseUrl = base;
    loginButtons = useLoginButtons && base != null && base.startsWith("https://");
  }

  public static boolean loginButtons() {
    return loginButtons;
  }

  /** Telegram login URL for the editor, or null when login buttons are not available. */
  public static String loginUrl(String chatId, String scriptId) {
    if (!loginButtons || baseUrl == null) {
      return null;
    }
    StringBuilder url = new StringBuilder(baseUrl).append("/tg-login");
    char separator = '?';
    if (chatId != null) {
      url.append(separator).append("chat=").append(URLEncoder.encode(chatId, StandardCharsets.UTF_8));
      separator = '&';
    }
    if (scriptId != null) {
      url.append(separator).append("script=").append(scriptId);
    }
    return url.toString();
  }

  /** Callback data of the fallback button. */
  public static String fallbackData(String scriptId) {
    return scriptId == null ? "bp:web:c" : "bp:web:s:" + scriptId;
  }

  public static boolean hasLoginButtons(InlineKeyboardMarkup keyboard) {
    return keyboard != null && keyboard.getKeyboard() != null && keyboard.getKeyboard().stream()
        .flatMap(List::stream).anyMatch(b -> b.getLoginUrl() != null);
  }

  /** Same keyboard with login buttons replaced by their callback fallbacks. */
  public static InlineKeyboardMarkup withoutLoginButtons(InlineKeyboardMarkup keyboard) {
    List<List<InlineKeyboardButton>> rows = new ArrayList<>();
    for (List<InlineKeyboardButton> row : keyboard.getKeyboard()) {
      List<InlineKeyboardButton> copy = new ArrayList<>();
      for (InlineKeyboardButton b : row) {
        if (b.getLoginUrl() == null) {
          copy.add(b);
        } else {
          Matcher m = SCRIPT.matcher(b.getLoginUrl().getUrl());
          copy.add(InlineKeyboardButton.builder().text(b.getText())
              .callbackData(fallbackData(m.find() ? m.group(1) : null)).build());
        }
      }
      rows.add(copy);
    }
    return InlineKeyboardMarkup.builder().keyboard(rows).build();
  }

  /** Telegram refused a login button (usually: domain not set in @BotFather). */
  public static void disable(String reason) {
    if (loginButtons) {
      loginButtons = false;
      LOGGER.warn("Telegram rejected login buttons ({}); falling back to private links. Set the "
          + "domain of {} in @BotFather → /setdomain and restart the bot.", reason, baseUrl);
    }
  }
}
