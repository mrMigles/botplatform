package ru.holyway.botplatform.web;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.bots.AbsSender;
import ru.holyway.botplatform.command.ScriptDescriber;
import ru.holyway.botplatform.command.ScriptViews;
import ru.holyway.botplatform.runtime.ScriptRuntime.LoadedScript;
import ru.holyway.botplatform.telegram.ui.Html;
import ru.holyway.botplatform.telegram.ui.Telegram;

import java.time.Duration;
import java.util.function.Supplier;

/**
 * Every change made in the web editor is announced in its chat, with who made it: nothing
 * happens to a chat's scripts silently. Repeated saves of one script within a few minutes update
 * the same message instead of flooding the chat.
 */
public class WebChangeNotifier {

  enum Change {
    CREATED("✨ новый скрипт"), EDITED("✏️ скрипт изменён"), RENAMED("🏷 скрипт переименован"),
    ENABLED("▶️ скрипт включён"), DISABLED("⏸ скрипт выключен"), DELETED("🗑 скрипт удалён");

    final String text;

    Change(String text) {
      this.text = text;
    }
  }

  private final Supplier<AbsSender> sender;
  private final ScriptViews views;
  private final Cache<String, Integer> recent = Caffeine.newBuilder()
      .expireAfterWrite(Duration.ofMinutes(5)).maximumSize(10_000).build();

  /** @param sender null when Telegram is not configured (local development) */
  public WebChangeNotifier(Supplier<AbsSender> sender, ScriptViews views) {
    this.sender = sender;
    this.views = views;
  }

  public void notify(WebUser user, LoadedScript script, Change change) {
    String chatId = script.record().chatId();
    AbsSender bot = sender == null ? null : sender.get();
    if (bot == null || chatId.equals(String.valueOf(user.id()))) {
      return; // nobody else to tell in the author's own private chat
    }
    Thread.ofVirtual().start(() -> send(bot, user, script, change));
  }

  static String header(WebUser user, Change change) {
    return "🛠 <b>Веб-редактор</b> · <a href=\"tg://user?id=" + user.id() + "\">"
        + Html.escape(Html.truncate(user.name() == null || user.name().isBlank()
        ? String.valueOf(user.id()) : user.name(), 40)) + "</a>: " + change.text;
  }

  private synchronized void send(AbsSender bot, WebUser user, LoadedScript script,
                                 Change change) {
    String id = script.record().id();
    String chatId = script.record().chatId();
    Integer previous = recent.getIfPresent(id);
    boolean withCard = change == Change.CREATED || change == Change.EDITED;
    String text = header(user, change) + (withCard ? "\n\n" + views.card(script, null)
        : " — #" + id + " «" + Html.escape(Html.truncate(ScriptDescriber.describe(script).title(), 60)) + "»");
    if (change == Change.DELETED) {
      recent.invalidate(id);
      Telegram.send(bot, chatId, text + "\nВосстановление в течение 30 дней — /trash",
          ScriptViews.restoreButton(id).build(), previous);
      return;
    }
    var keyboard = views.cardKeyboard(script, false).build();
    if (previous != null && withCard) {
      Telegram.edit(bot, chatId, previous, text, keyboard);
      return;
    }
    Message sent = Telegram.send(bot, chatId, text, keyboard, null);
    if (sent != null && withCard) {
      recent.put(id, sent.getMessageId());
      if (change == Change.CREATED) views.rememberCreation(script, sent.getMessageId());
    }
  }
}
