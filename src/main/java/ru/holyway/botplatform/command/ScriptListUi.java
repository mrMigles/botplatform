package ru.holyway.botplatform.command;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.bots.AbsSender;
import ru.holyway.botplatform.runtime.ScriptRuntime;
import ru.holyway.botplatform.runtime.ScriptRuntime.LoadedScript;
import ru.holyway.botplatform.storage.ErrorLogStore;
import ru.holyway.botplatform.storage.ScriptError;
import ru.holyway.botplatform.storage.ScriptRecord;
import ru.holyway.botplatform.telegram.ui.Html;
import ru.holyway.botplatform.telegram.ui.Keyboard;
import ru.holyway.botplatform.telegram.ui.Telegram;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * /list and /find: a single message that is edited in place (pages, search, feature groups,
 * script cards). The legacy /list posted one message per script and could flood a chat.
 */
public class ScriptListUi implements ChatCommand, CallbackHandler {

  static final int PAGE_SIZE = 8;
  static final int PAGE_SIZE_FULL = 4;
  static final int CODE_PREVIEW = 350;

  /** Search query and view mode of a list message; lost on restart, which only resets them. */
  private record ListState(String query, boolean full) {
  }

  /** A row of the list: a feature group or a single script. */
  private record Entry(String feature, List<LoadedScript> scripts) {
    boolean isGroup() {
      return feature != null;
    }
  }

  private final ScriptRuntime runtime;
  private final ScriptViews views;
  private final ErrorLogStore errors;
  private final Cache<String, ListState> states = Caffeine.newBuilder()
      .expireAfterAccess(Duration.ofHours(6)).maximumSize(10_000).build();

  public ScriptListUi(ScriptRuntime runtime, ScriptViews views, ErrorLogStore errors) {
    this.runtime = runtime;
    this.views = views;
    this.errors = errors;
  }

  @Override
  public List<String> names() {
    return List.of("list", "find");
  }

  @Override
  public String description() {
    return "скрипты чата: список, поиск (/list текст), управление";
  }

  @Override
  public void handle(CommandContext ctx) {
    String query = ctx.args().isBlank() ? null : ctx.args().trim();
    Page page = page(ctx.chatId(), query, 0);
    Message sent = ctx.send(page.text, page.keyboard.build());
    if (sent != null && query != null) {
      states.put(key(ctx.chatId(), sent.getMessageId()), new ListState(query, false));
    }
  }

  @Override
  public Set<String> prefixes() {
    return Set.of("l", "v", "s", "t", "d", "D", "c", "e", "f", "F", "G", "x", "S");
  }

  @Override
  public void handle(CallbackQuery query, Message message, String[] parts, AbsSender sender) {
    String chatId = String.valueOf(message.getChatId());
    Integer messageId = message.getMessageId();
    long userId = query.getFrom().getId();
    boolean privateChat = message.getChat() != null && message.getChat().isUserChat();
    String action = parts[1];
    String arg = parts.length > 2 ? parts[2] : "";
    switch (action) {
      case "x" -> Telegram.delete(sender, chatId, messageId);
      case "l" -> {
        ListState state = states.getIfPresent(key(chatId, messageId));
        Page page = page(chatId, state == null ? null : state.query(), parseInt(arg),
            state != null && state.full());
        Telegram.edit(sender, chatId, messageId, page.text, page.keyboard.build());
      }
      case "v" -> { // toggle "show in full"
        ListState state = states.getIfPresent(key(chatId, messageId));
        ListState next = new ListState(state == null ? null : state.query(),
            state == null || !state.full());
        states.put(key(chatId, messageId), next);
        Page page = page(chatId, next.query(), 0, next.full());
        Telegram.edit(sender, chatId, messageId, page.text, page.keyboard.build());
      }
      case "f" -> showFeature(sender, chatId, messageId, arg);
      case "F", "G" -> deleteFeature(sender, query, chatId, messageId, arg, userId, privateChat,
          action.equals("G"));
      default -> {
        LoadedScript script = runtime.find(arg).filter(s -> s.record().chatId().equals(chatId))
            .orElse(null);
        if (script == null) {
          Telegram.answer(sender, query.getId(), "Скрипт не найден (уже удалён?)", false);
          return;
        }
        handleScript(action, script, sender, query, chatId, messageId, userId, privateChat);
      }
    }
  }

  private void handleScript(String action, LoadedScript script, AbsSender sender,
                            CallbackQuery query, String chatId, Integer messageId, long userId,
                            boolean privateChat) {
    switch (action) {
      case "s" -> showCard(sender, chatId, messageId, script);
      case "S" -> {
        // Upgrade older cards without sending another copy of the code.
        showCard(sender, chatId, messageId, script);
        Telegram.answer(sender, query.getId(),
            "Нажмите «Поделиться» ещё раз и выберите чат с ботом.", true);
      }
      case "c" -> {
        String extension = ScriptRecord.ENGINE_JS.equals(script.record().engine()) ? "js" : "groovy";
        Telegram.sendDocument(sender, chatId, "script-" + script.record().id() + "." + extension,
            script.record().source(), "📜 #" + script.record().id());
      }
      case "e" -> {
        List<ScriptError> recent = errors.recentForScript(script.record().id(), 5);
        StringBuilder text = new StringBuilder("⚠️ <b>Последние ошибки #")
            .append(script.record().id()).append("</b>\n\n");
        if (recent.isEmpty()) {
          text.append("Ошибок нет 🎉");
        }
        for (ScriptError e : recent) {
          text.append("🕒 ").append(views.formatTime(e.at())).append('\n')
              .append(Html.code(Html.truncate(e.message(), 500))).append("\n\n");
        }
        Telegram.edit(sender, chatId, messageId, text.toString(), Keyboard.create()
            .button("« К скрипту", "bp:s:" + script.record().id()).button("✖ Закрыть", "bp:x")
            .build());
      }
      case "t" -> {
        if (!views.canManage(script, chatId, userId, privateChat)) {
          denied(sender, query);
          return;
        }
        LoadedScript updated = runtime.setEnabled(script.record().id(), !script.record().enabled())
            .orElse(script);
        Telegram.answer(sender, query.getId(), updated.record().enabled() ? "Включён" : "Выключен",
            false);
        showCard(sender, chatId, messageId, updated);
      }
      case "d" -> {
        if (!views.canManage(script, chatId, userId, privateChat)) {
          denied(sender, query);
          return;
        }
        Telegram.edit(sender, chatId, messageId, "🗑 Удалить скрипт <b>#" + script.record().id()
                + "</b>?\n" + Html.escape(Html.truncate(ScriptDescriber.describe(script).title(), 100))
                + "\nВосстановление в течение 30 дней — /trash.",
            Keyboard.create().button("Да, удалить", "bp:D:" + script.record().id())
                .button("Отмена", "bp:s:" + script.record().id()).build());
      }
      case "D" -> {
        if (!views.canManage(script, chatId, userId, privateChat)) {
          denied(sender, query);
          return;
        }
        var removed = views.archive(script, userId);
        if (removed.isEmpty()) {
          Telegram.answer(sender, query.getId(), "Скрипт изменился. Откройте /list ещё раз.", true);
          return;
        }
        Telegram.answer(sender, query.getId(), "Скрипт удалён", false);
        var entry = removed.get();
        String receipt = views.deletion(entry);
        var restore = ScriptViews.restoreButton(entry.id()).build();
        Message sent = Telegram.send(sender, chatId, receipt, restore,
            entry.messageId() == null ? messageId : entry.messageId());
        if (sent == null) {
          Telegram.edit(sender, chatId, messageId, receipt, restore);
        } else {
          Page page = page(chatId, null, 0);
          Telegram.edit(sender, chatId, messageId, page.text, page.keyboard.build());
        }
      }
      default -> Telegram.answer(sender, query.getId(), "Неизвестное действие", false);
    }
  }

  private void showCard(AbsSender sender, String chatId, Integer messageId, LoadedScript script) {
    Map<String, ScriptViews.Usage> usage = views.usage24h(chatId);
    Telegram.edit(sender, chatId, messageId, views.card(script, usage.get(script.record().id())),
        views.cardKeyboard(script, true).build());
  }

  private void showFeature(AbsSender sender, String chatId, Integer messageId, String hash) {
    String feature = featureByHash(chatId, hash);
    if (feature == null) {
      Page page = page(chatId, null, 0);
      Telegram.edit(sender, chatId, messageId, page.text, page.keyboard.build());
      return;
    }
    List<LoadedScript> scripts = runtime.list(chatId).stream()
        .filter(s -> feature.equals(s.record().feature())).toList();
    StringBuilder text = new StringBuilder("📦 <b>").append(Html.escape(feature))
        .append("</b> · ").append(scripts.size()).append(" скр.\n\n");
    Keyboard keyboard = Keyboard.create();
    for (int i = 0; i < scripts.size(); i++) {
      LoadedScript s = scripts.get(i);
      text.append(line(i + 1, s)).append('\n');
      keyboard.button(ScriptViews.buttonLabel(i + 1, s), "bp:s:" + s.record().id()).row();
    }
    if (ScriptViews.webEnabled()) {
      keyboard.editor("🛠 Открыть в редакторе", chatId, null).row();
    }
    keyboard.share(views.shareUrl(scripts)).row();
    keyboard.button("🗑 Удалить фичу", "bp:F:" + hash).row()
        .button("« К списку", "bp:l:0").button("✖ Закрыть", "bp:x");
    Telegram.edit(sender, chatId, messageId, text.toString(), keyboard.build());
  }

  private void deleteFeature(AbsSender sender, CallbackQuery query, String chatId,
                             Integer messageId, String hash, long userId, boolean privateChat,
                             boolean confirmed) {
    String feature = featureByHash(chatId, hash);
    if (feature == null) {
      Telegram.answer(sender, query.getId(), "Фича не найдена", false);
      return;
    }
    List<LoadedScript> scripts = runtime.list(chatId).stream()
        .filter(s -> feature.equals(s.record().feature())).toList();
    boolean allowed = scripts.stream()
        .allMatch(s -> views.canManage(s, chatId, userId, privateChat));
    if (!allowed) {
      denied(sender, query);
      return;
    }
    if (!confirmed) {
      Telegram.edit(sender, chatId, messageId, "🗑 Удалить фичу <b>" + Html.escape(feature)
              + "</b> и все её скрипты (" + scripts.size() + ")? Восстановление — /trash.",
          Keyboard.create().button("Да, удалить", "bp:G:" + hash).button("Отмена", "bp:f:" + hash)
              .build());
      return;
    }
    long removed = scripts.stream().filter(s -> views.archive(s, userId).isPresent()).count();
    Telegram.edit(sender, chatId, messageId, "🗑 Фича «" + Html.escape(feature) + "» удалена ("
        + removed + " скр.)\nВосстановление в течение 30 дней — /trash", null);
  }

  record Page(String text, Keyboard keyboard) {
  }

  Page page(String chatId, String query, int pageIndex) {
    return page(chatId, query, pageIndex, false);
  }

  Page page(String chatId, String query, int pageIndex, boolean full) {
    List<LoadedScript> all = runtime.list(chatId);
    // the full view is flat: every script with its complete description and code
    List<Entry> entries = full && query == null
        ? all.stream().map(s -> new Entry(null, List.of(s))).toList() : entries(all, query);
    int pageSize = full ? PAGE_SIZE_FULL : PAGE_SIZE;
    int pages = Math.max(1, (entries.size() + pageSize - 1) / pageSize);
    int current = Math.min(Math.max(0, pageIndex), pages - 1);
    StringBuilder text = new StringBuilder("📜 <b>Скрипты чата</b> · ").append(all.size())
        .append(" шт.");
    if (query != null) {
      text.append(" · 🔎 «").append(Html.escape(query)).append("»: ")
          .append(entries.size()).append(" найдено");
    }
    text.append('\n');
    long broken = all.stream().filter(s -> s.loadError() != null).count();
    long disabled = all.stream().filter(s -> s.loadError() == null && !s.active()).count();
    long review = all.stream().filter(LoadedScript::legacyUnsafe).count();
    if (broken + disabled + review > 0) {
      text.append(disabled > 0 ? "⏸ выключено: " + disabled + "  " : "")
          .append(broken > 0 ? "💥 сломано: " + broken + "  " : "")
          .append(review > 0 ? "⚠️ на ревью: " + review : "").append('\n');
    }
    Keyboard keyboard = Keyboard.create();
    if (entries.isEmpty()) {
      text.append(query == null
          ? "\nСкриптов пока нет. Отправьте <code>script()...</code>, <code>/js код</code> или "
          + "попросите <code>/ai</code> сделать фичу. Удалённые скрипты — /trash."
          : "\nНичего не найдено.");
    } else {
      int from = current * pageSize;
      text.append('\n');
      for (int i = from; i < Math.min(entries.size(), from + pageSize); i++) {
        Entry e = entries.get(i);
        if (e.isGroup()) {
          text.append("<b>").append(i + 1).append(".</b> 📦 <b>").append(Html.escape(e.feature()))
              .append("</b> — ").append(e.scripts().size()).append(" скр.: ")
              .append(Html.escape(Html.truncate(String.join("; ", e.scripts().stream()
                  .map(x -> ScriptDescriber.describe(x).title()).toList()), 120))).append('\n');
        } else if (full) {
          text.append(fullLine(i + 1, e.scripts().get(0))).append('\n');
        } else {
          text.append(line(i + 1, e.scripts().get(0))).append('\n');
        }
        if (e.isGroup()) {
          keyboard.button("📦 " + Html.truncate(e.feature(), 40) + " (" + e.scripts().size() + ")",
              "bp:f:" + featureHash(e.feature()));
        } else {
          keyboard.button(ScriptViews.buttonLabel(i + 1, e.scripts().get(0)),
              "bp:s:" + e.scripts().get(0).record().id());
        }
        keyboard.row();
      }
    }
    if (pages > 1) {
      keyboard.button(current > 0 ? "‹" : "·", "bp:l:" + Math.max(0, current - 1))
          .button((current + 1) + " / " + pages, "bp:l:" + current)
          .button(current < pages - 1 ? "›" : "·", "bp:l:" + Math.min(pages - 1, current + 1))
          .row();
    }
    if (!entries.isEmpty()) {
      keyboard.button(full ? "📋 Кратко" : "📖 Полностью", "bp:v");
    }
    if (ScriptViews.webEnabled()) {
      keyboard.editor("🛠 Редактор", chatId, null);
    }
    keyboard.button("✖", "bp:x");
    if (full) {
      text.append("\n<i>«текст» — точное совпадение · «текст…» — начинается с · …текст… — "
          + "содержит</i>");
    }
    if (pages > 1 || query != null) {
      text.append("\n<i>Поиск: /list текст</i>");
    }
    return new Page(text.toString(), keyboard);
  }

  /** Complete description of a script with the beginning of its code. */
  static String fullLine(int index, LoadedScript s) {
    ScriptDescriber.Description d = ScriptDescriber.describe(s);
    ScriptRecord r = s.record();
    StringBuilder line = new StringBuilder("<b>").append(index).append(".</b> ")
        .append(ScriptViews.status(s)).append(s.legacyUnsafe() ? "⚠️" : "").append(' ')
        .append("<b>").append(Html.escape(d.title())).append("</b>")
        .append(" · <code>#").append(r.id()).append("</code>\n");
    if (!d.triggers().isEmpty()) {
      line.append("🎯 ").append(Html.escape(String.join(", ", d.triggers()))).append('\n');
    }
    if (r.feature() != null) {
      line.append("📦 ").append(Html.escape(r.feature())).append('\n');
    }
    if (s.loadError() != null) {
      line.append("💥 ").append(Html.escape(Html.truncate(s.loadError(), 160))).append('\n');
    }
    String code = r.source().strip();
    line.append("<pre>").append(Html.escape(code.length() > CODE_PREVIEW
        ? code.substring(0, CODE_PREVIEW) + " …" : code)).append("</pre>");
    return line.toString();
  }

  /** "3. ✅ «привет» → отвечает" plus the remaining triggers on a second line. */
  static String line(int index, LoadedScript s) {
    ScriptDescriber.Description d = ScriptDescriber.describe(s);
    StringBuilder line = new StringBuilder("<b>").append(index).append(".</b> ")
        .append(ScriptViews.status(s)).append(s.legacyUnsafe() ? "⚠️" : "").append(' ')
        .append(Html.escape(Html.truncate(d.title(), 70)));
    boolean named = s.record().name() != null && !s.record().name().isBlank();
    List<String> extra = named ? d.triggers() : d.triggers().stream().skip(1).toList();
    if (!extra.isEmpty()) {
      line.append("\n      <i>").append(Html.escape(Html.truncate(String.join(", ", extra), 90)))
          .append("</i>");
    }
    return line.toString();
  }

  /** Feature groups first, then ungrouped scripts in execution order. Search is flat. */
  private static List<Entry> entries(List<LoadedScript> scripts, String query) {
    List<Entry> result = new ArrayList<>();
    if (query != null) {
      String q = query.toLowerCase(Locale.ROOT);
      for (LoadedScript s : scripts) {
        ScriptRecord r = s.record();
        if (r.source().toLowerCase(Locale.ROOT).contains(q) || r.id().equalsIgnoreCase(query)
            || (r.feature() != null && r.feature().toLowerCase(Locale.ROOT).contains(q))
            || (r.name() != null && r.name().toLowerCase(Locale.ROOT).contains(q))) {
          result.add(new Entry(null, List.of(s)));
        }
      }
      return result;
    }
    Map<String, List<LoadedScript>> groups = new LinkedHashMap<>();
    scripts.stream().filter(s -> s.record().feature() != null)
        .sorted(Comparator.comparing(s -> s.record().feature()))
        .forEach(s -> groups.computeIfAbsent(s.record().feature(), k -> new ArrayList<>()).add(s));
    groups.forEach((feature, list) -> result.add(new Entry(feature, list)));
    scripts.stream().filter(s -> s.record().feature() == null)
        .forEach(s -> result.add(new Entry(null, List.of(s))));
    return result;
  }

  static String featureHash(String feature) {
    return Integer.toHexString(Objects.hashCode(feature));
  }

  private String featureByHash(String chatId, String hash) {
    return runtime.list(chatId).stream().map(s -> s.record().feature()).filter(Objects::nonNull)
        .filter(f -> featureHash(f).equals(hash)).findFirst().orElse(null);
  }

  private static void denied(AbsSender sender, CallbackQuery query) {
    Telegram.answer(sender, query.getId(),
        "Недостаточно прав: менять скрипт может автор или администратор чата", true);
  }

  private static String key(String chatId, Integer messageId) {
    return chatId + ":" + messageId;
  }

  private static int parseInt(String value) {
    try {
      return Integer.parseInt(value);
    } catch (NumberFormatException e) {
      return 0;
    }
  }
}
