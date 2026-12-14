package ru.holyway.botplatform.command;

import ru.holyway.botplatform.config.BotProperties;
import ru.holyway.botplatform.runtime.PermissionService;
import ru.holyway.botplatform.runtime.ScriptRuntime.LoadedScript;
import ru.holyway.botplatform.stats.StatsCollector;
import ru.holyway.botplatform.storage.ScriptRecord;
import ru.holyway.botplatform.storage.StatDelta;
import ru.holyway.botplatform.storage.StatsStore;
import ru.holyway.botplatform.telegram.ui.Html;
import ru.holyway.botplatform.telegram.ui.Keyboard;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Rendering of scripts for the chat UI and the shared permission rules. */
public class ScriptViews {

  /** Every script card starts with this marker; replies to a card edit the script. */
  static final Pattern CARD_HEADER = Pattern.compile("^📜 #([A-Za-z0-9]{6,20})");
  private static final int MAX_CODE = 2800;

  public record Usage(long executions, long errors, long totalMillis) {
    long avg() {
      return executions == 0 ? 0 : totalMillis / executions;
    }
  }

  private final StatsStore statsStore;
  private final StatsCollector stats;
  private final PermissionService permissions;
  private final DateTimeFormatter dates;

  public ScriptViews(StatsStore statsStore, StatsCollector stats, PermissionService permissions,
                     BotProperties properties) {
    this.statsStore = statsStore;
    this.stats = stats;
    this.permissions = permissions;
    this.dates = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")
        .withZone(ZoneId.of(properties.timezone()));
  }

  public String formatTime(Instant instant) {
    return instant == null ? "—" : dates.format(instant);
  }

  /** Executions per script id for the last 24 hours (including not yet flushed counters). */
  public Map<String, Usage> usage24h(String chatId) {
    Instant now = Instant.now();
    List<StatDelta> buckets = new ArrayList<>(statsStore.range(
        now.minus(24, ChronoUnit.HOURS).truncatedTo(ChronoUnit.HOURS), now.plusSeconds(3600)));
    buckets.addAll(stats.pendingSnapshot());
    Map<String, Usage> result = new HashMap<>();
    for (StatDelta d : buckets) {
      if (chatId != null && !chatId.equals(d.chatId())) {
        continue;
      }
      result.merge(d.scriptId(), new Usage(d.executions(), d.errors(), d.totalMillis()),
          (a, b) -> new Usage(a.executions + b.executions, a.errors + b.errors,
              a.totalMillis + b.totalMillis));
    }
    return result;
  }

  public static String status(LoadedScript s) {
    if (s.loadError() != null) {
      return "💥";
    }
    if (!s.active()) {
      return "⏸";
    }
    if (s.scheduled()) {
      return "⏰";
    }
    return "✅";
  }

  public static String engineLabel(ScriptRecord r) {
    return ScriptRecord.ENGINE_JS.equals(r.engine()) ? "JS v2" : "Groovy v1";
  }

  private static volatile boolean webEnabled;

  /** Set when BOT_WEB_URL is configured: lists and cards then offer the web editor. */
  public static void setWebEnabled(boolean enabled) {
    webEnabled = enabled;
  }

  public static boolean webEnabled() {
    return webEnabled;
  }

  public static String buttonLabel(int index, LoadedScript s) {
    String warn = s.legacyUnsafe() ? "⚠️" : "";
    return status(s) + warn + " " + index + " · "
        + Html.truncate(ScriptDescriber.describe(s).title(), 36);
  }

  public String card(LoadedScript s, Usage usage) {
    ScriptRecord r = s.record();
    StringBuilder text = new StringBuilder();
    text.append("📜 #").append(r.id()).append(" · ").append(engineLabel(r)).append(" · ")
        .append(status(s)).append(' ').append(statusText(s)).append('\n');
    ScriptDescriber.Description description = ScriptDescriber.describe(s);
    text.append("🏷 ").append(Html.bold(description.title())).append('\n');
    if (!description.triggers().isEmpty()) {
      text.append("🎯 Срабатывает на: ").append(Html.escape(description.triggersLine()))
          .append('\n');
    }
    if (r.feature() != null) {
      text.append("📦 Фича: ").append(Html.escape(r.feature())).append('\n');
    }
    text.append("👤 Автор: ").append(r.ownerId() == 0 ? "неизвестен" : "<code>" + r.ownerId() + "</code>")
        .append(" · 🕒 ").append(formatTime(r.updatedAt() != null ? r.updatedAt() : r.createdAt()))
        .append(" · ").append(originText(r.origin())).append('\n');
    Usage u = usage == null ? new Usage(0, 0, 0) : usage;
    text.append("⚡ За 24ч: ").append(u.executions).append(" запусков · ")
        .append(u.errors > 0 ? "❗" : "").append(u.errors).append(" ошибок · ~")
        .append(u.avg()).append(" мс\n");
    if (s.legacyUnsafe()) {
      text.append("⚠️ Скрипт пропущен только старым (небезопасным) валидатором — проверьте и "
          + "пересохраните его.\n");
    }
    if (s.loadError() != null) {
      text.append("💥 Не компилируется: ").append(Html.escape(Html.truncate(s.loadError(), 400)))
          .append('\n');
    }
    String language = ScriptRecord.ENGINE_JS.equals(r.engine()) ? "javascript" : "groovy";
    String code = r.source();
    boolean cut = code.length() > MAX_CODE;
    text.append('\n').append(Html.pre(cut ? code.substring(0, MAX_CODE) + "\n…" : code, language));
    if (cut) {
      text.append('\n').append(CUT_NOTE);
    }
    text.append("\n<i>Ответьте на это сообщение новым кодом, чтобы изменить скрипт.</i>");
    return text.toString();
  }

  /** Longest share message Telegram accepts (4096) with some room. */
  static final int MAX_SHARE = 4000;

  /**
   * The text that installs the script wherever it is sent or forwarded: "/js code" for v2,
   * the bare "script()..." source for v1. Null when the code does not fit into a message.
   */
  public static String shareText(ScriptRecord r) {
    String text = ScriptRecord.ENGINE_JS.equals(r.engine()) ? "/js " + r.source() : r.source();
    return text.length() > MAX_SHARE ? null : text;
  }

  /** Marks a card whose code was cut: the full source is then taken from the script itself. */
  static final String CUT_NOTE = "Код обрезан — полный текст кнопкой «📄 Файлом».";

  public static Keyboard cardKeyboard(LoadedScript s, boolean backToList) {
    String id = s.record().id();
    Keyboard keyboard = Keyboard.create()
        .button(s.record().enabled() ? "⏸ Выключить" : "▶️ Включить", "bp:t:" + id)
        .button("🗑 Удалить", "bp:d:" + id)
        .row()
        .button("📄 Файлом", "bp:c:" + id)
        .button("⚠️ Ошибки", "bp:e:" + id)
        .row()
        .button("📤 Поделиться", "bp:S:" + id)
        .row();
    if (webEnabled) {
      keyboard.editor("🛠 Открыть в редакторе", s.record().chatId(), id).row();
    }
    if (backToList) {
      keyboard.button("« К списку", "bp:l:0");
    }
    return keyboard.button("✖ Закрыть", "bp:x");
  }

  static String statusText(LoadedScript s) {
    if (s.loadError() != null) {
      return "сломан";
    }
    if (!s.record().enabled()) {
      return "выключен";
    }
    if (s.compiled() != null && !s.compiled().enabledInSource()) {
      return "выключен в коде";
    }
    return s.scheduled() ? "по расписанию" : "активен";
  }

  static String originText(String origin) {
    if (origin == null) {
      return "чат";
    }
    return switch (origin) {
      case "ai" -> "🧠 AI";
      case "migration" -> "перенесён";
      default -> "чат";
    };
  }

  /** Script id referenced by a bot card the user replied to, if any. */
  public static String cardId(String text) {
    if (text == null) {
      return null;
    }
    Matcher m = CARD_HEADER.matcher(text);
    return m.find() ? m.group(1) : null;
  }

  /**
   * The author, Telegram administrators of the chat and the owner of a private chat may change a
   * script. Legacy scripts without a known owner belong to the chat administrators.
   */
  public boolean canManage(LoadedScript s, String chatId, long userId, boolean privateChat) {
    if (!s.record().chatId().equals(chatId)) {
      return false; // buttons and replies act only on scripts of the chat they are used in
    }
    long owner = s.record().ownerId();
    return privateChat || (owner != 0 && owner == userId)
        || permissions.isChatAdmin(chatId, userId);
  }

  public PermissionService permissions() {
    return permissions;
  }
}
