package ru.holyway.botplatform.stats;

import org.telegram.telegrambots.meta.api.methods.ParseMode;
import org.telegram.telegrambots.meta.api.methods.send.SendPhoto;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageMedia;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.InputFile;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.media.InputMediaPhoto;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import ru.holyway.botplatform.command.CallbackHandler;
import ru.holyway.botplatform.command.ChatCommand;
import ru.holyway.botplatform.command.CommandContext;
import ru.holyway.botplatform.runtime.PermissionService;
import ru.holyway.botplatform.runtime.ScriptRuntime.LoadedScript;
import ru.holyway.botplatform.storage.StatDelta;
import ru.holyway.botplatform.telegram.ui.Html;
import ru.holyway.botplatform.telegram.ui.Keyboard;
import ru.holyway.botplatform.telegram.ui.Telegram;

import java.io.ByteArrayInputStream;
import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * /stats (alias /metrics) — bot administrators only (BOT_ADMINS). One photo message with a
 * chart and a caption, switched in place by buttons: section × period.
 */
public class StatsCommand implements ChatCommand, CallbackHandler {

  /** Facts about the running instance, supplied lazily to avoid bean cycles. */
  public record SystemInfo(String instance, boolean leader, int[] queues, String aiModel) {
  }

  enum View {
    OVERVIEW("ov", "📈 Обзор"), CHATS("ch", "💬 Чаты"), SCRIPTS("sc", "📜 Скрипты"),
    ERRORS("er", "⚠️ Ошибки"), AI("ai", "🧠 AI"), SYSTEM("sy", "🖥 Система");

    final String code;
    final String label;

    View(String code, String label) {
      this.code = code;
      this.label = label;
    }

    static View of(String code) {
      for (View v : values()) {
        if (v.code.equals(code)) {
          return v;
        }
      }
      return OVERVIEW;
    }
  }

  record Rendered(byte[] png, String caption) {
  }

  private final StatsService stats;
  private final StatsCollector collector;
  private final PermissionService permissions;
  private final Supplier<SystemInfo> system;

  public StatsCommand(StatsService stats, StatsCollector collector,
                      PermissionService permissions, Supplier<SystemInfo> system) {
    this.stats = stats;
    this.collector = collector;
    this.permissions = permissions;
    this.system = system;
  }

  @Override
  public List<String> names() {
    return List.of("stats", "metrics");
  }

  @Override
  public String description() {
    return "📊 статистика бота (только для админов бота)";
  }

  @Override
  public boolean consumes() {
    return true;
  }

  @Override
  public void handle(CommandContext ctx) throws TelegramApiException {
    if (!permissions.isBotAdmin(ctx.userId())) {
      ctx.reply(permissions.botAdminsConfigured()
          ? "📊 Статистика доступна только администраторам бота"
          : "📊 Администраторы бота не настроены. Добавьте свой ID в переменную окружения "
          + "<code>BOT_ADMINS</code>: <code>" + ctx.userId() + "</code>");
      return;
    }
    Rendered rendered = render(View.OVERVIEW, StatsService.Period.DAY);
    ctx.sender().execute(SendPhoto.builder().chatId(ctx.chatId())
        .photo(new InputFile(new ByteArrayInputStream(rendered.png()), "stats.png"))
        .caption(rendered.caption()).parseMode(ParseMode.HTML)
        .replyMarkup(keyboard(View.OVERVIEW, StatsService.Period.DAY).build()).build());
  }

  @Override
  public Set<String> prefixes() {
    return Set.of("st");
  }

  @Override
  public void handle(CallbackQuery query, Message message, String[] parts, AbsSender sender)
      throws TelegramApiException {
    if (!permissions.isBotAdmin(query.getFrom().getId())) {
      Telegram.answer(sender, query.getId(), "Только для администраторов бота", true);
      return;
    }
    View view = View.of(parts.length > 2 ? parts[2] : "ov");
    StatsService.Period period = StatsService.Period.of(parts.length > 3 ? parts[3] : "24h");
    Rendered rendered = render(view, period);
    InputMediaPhoto media = new InputMediaPhoto();
    media.setMedia(new ByteArrayInputStream(rendered.png()), "stats.png");
    media.setCaption(rendered.caption());
    media.setParseMode(ParseMode.HTML);
    try {
      sender.execute(EditMessageMedia.builder().chatId(String.valueOf(message.getChatId()))
          .messageId(message.getMessageId()).media(media)
          .replyMarkup(keyboard(view, period).build()).build());
    } catch (TelegramApiException e) {
      if (e.getMessage() == null || !e.getMessage().contains("not modified")) {
        throw e;
      }
    }
  }

  static Keyboard keyboard(View view, StatsService.Period period) {
    Keyboard keyboard = Keyboard.create();
    for (StatsService.Period p : StatsService.Period.values()) {
      keyboard.button((p == period ? "• " : "") + p.label(), "bp:st:" + view.code + ":" + p.code());
    }
    keyboard.row();
    int i = 0;
    for (View v : View.values()) {
      keyboard.button((v == view ? "• " : "") + v.label, "bp:st:" + v.code + ":" + period.code());
      if (++i % 3 == 0) {
        keyboard.row();
      }
    }
    return keyboard.row().button("✖ Закрыть", "bp:x");
  }

  Rendered render(View view, StatsService.Period period) {
    List<StatDelta> buckets = stats.buckets(period);
    StatsService.Totals totals = stats.totals(buckets);
    String head = "📊 <b>Статистика · " + period.label() + "</b>\n";
    return switch (view) {
      case OVERVIEW -> {
        StatsService.Series series = stats.series(period, buckets);
        byte[] png = ChartRenderer.timeline("Активность", period.label() + " · сообщения и запуски "
            + "скриптов", series.labels(), List.of(
            new ChartRenderer.Panel("Сообщения", series.messages(), null),
            new ChartRenderer.Panel("Запуски скриптов", series.executions(), series.errors())));
        StatsService.ScriptSummary s = stats.scripts();
        StatsService.AiSummary ai = stats.ai(period);
        String caption = head
            + "💬 Сообщений: <b>" + ChartRenderer.format(totals.messages()) + "</b> · активных чатов: "
            + totals.activeChats() + " из " + stats.knownChats() + "\n"
            + "⚡ Запусков: <b>" + ChartRenderer.format(totals.executions()) + "</b> · ❗ ошибок: "
            + totals.errors() + String.format(" (%.1f%%)", totals.errorRate()) + "\n"
            + "⏱ Среднее: " + totals.avgMillis() + " мс · максимум: " + millis(totals.maxMillis()) + "\n"
            + "📜 Скриптов: <b>" + s.total() + "</b> в " + s.chats() + " чатах (v1 " + s.groovy()
            + " · v2 " + s.js() + " · 🧠 " + s.fromAi() + ")\n"
            + (s.disabled() + s.broken() + s.review() > 0 ? "⏸ " + s.disabled() + " · 💥 "
            + s.broken() + " · ⚠️ на ревью " + s.review() + "\n" : "")
            + "🧠 AI-запросов: " + ai.requests() + " (✅ " + ai.done() + " · ❌ " + ai.failed()
            + " · ⏳ " + ai.rejected() + ") · 🪙 " + ChartRenderer.format(stats.tokens(buckets)
            .total()) + " ток. · " + usd(stats.tokens(buckets).usd()) + "\n"
            + uptime();
        yield new Rendered(png, caption);
      }
      case CHATS -> {
        List<StatsService.Ranked> top = stats.topChats(buckets, 12);
        byte[] png = ChartRenderer.ranking("Топ чатов", period.label() + " · запуски скриптов",
            top.stream().map(StatsService.Ranked::name).toList(),
            top.stream().map(StatsService.Ranked::value).toList(),
            top.stream().map(StatsService.Ranked::errors).toList());
        StringBuilder caption = new StringBuilder(head).append("💬 <b>Самые активные чаты</b>\n");
        top.stream().limit(8).forEach(r -> caption.append("• ").append(Html.escape(
            Html.truncate(r.name(), 40))).append(" — ").append(r.value()).append('\n'));
        yield new Rendered(png, caption.toString());
      }
      case SCRIPTS -> {
        List<StatsService.Ranked> top = stats.topScripts(buckets, 12, false);
        byte[] png = ChartRenderer.ranking("Топ скриптов", period.label() + " · запуски",
            top.stream().map(StatsService.Ranked::name).toList(),
            top.stream().map(StatsService.Ranked::value).toList(),
            top.stream().map(StatsService.Ranked::errors).toList());
        StatsService.ScriptSummary s = stats.scripts();
        String caption = head + "📜 Всего " + s.total() + " · ⏰ по расписанию " + s.scheduled()
            + " · ⏸ выключено " + s.disabled() + " · 💥 сломано " + s.broken() + "\n"
            + "Groovy v1: " + s.groovy() + " · JS v2: " + s.js() + " · от AI: " + s.fromAi();
        yield new Rendered(png, caption);
      }
      case ERRORS -> {
        List<StatsService.Ranked> top = stats.topScripts(buckets, 12, true);
        byte[] png = ChartRenderer.ranking("Скрипты с ошибками", period.label()
                + " · всего ошибок " + totals.errors(),
            top.stream().map(StatsService.Ranked::name).toList(),
            top.stream().map(StatsService.Ranked::errors).toList(), null);
        StringBuilder caption = new StringBuilder(head).append("⚠️ Ошибок: ").append(totals.errors())
            .append(String.format(" (%.1f%% запусков)", totals.errorRate())).append('\n');
        List<LoadedScript> review = stats.needingReview();
        if (!review.isEmpty()) {
          caption.append("\n🔎 <b>Требуют внимания</b> (").append(review.size()).append("):\n");
          review.stream().limit(6).forEach(s -> caption.append(s.loadError() != null ? "💥 " : "⚠️ ")
              .append("#").append(s.record().id()).append(" ")
              .append(Html.escape(Html.truncate(s.record().title(), 35))).append('\n'));
        }
        yield new Rendered(png, Html.truncate(caption.toString(), 1000));
      }
      case AI -> {
        StatsService.Series series = stats.series(period, buckets);
        byte[] png = ChartRenderer.timeline("AI-агент", period.label() + " · запросы и токены",
            series.labels(), List.of(new ChartRenderer.Panel("Запросы", series.ai(),
                series.aiErrors()), new ChartRenderer.Panel("Токены", series.tokens(), null)));
        StatsService.AiSummary ai = stats.ai(period);
        StatsService.TokenUsage tokens = stats.tokens(buckets);
        StringBuilder caption = new StringBuilder(head).append("🧠 Запросов: ").append(ai.requests())
            .append(" · ✅ ").append(ai.done()).append(" · ❌ ").append(ai.failed())
            .append(" · ⏳ отклонено лимитом: ").append(ai.rejected()).append(" · 👤 ")
            .append(ai.users()).append('\n')
            .append("🪙 Токены: <b>").append(ChartRenderer.format(tokens.total()))
            .append("</b> (вход ").append(ChartRenderer.format(tokens.input())).append(" · выход ")
            .append(ChartRenderer.format(tokens.output())).append(") · 💵 <b>")
            .append(usd(tokens.usd())).append("</b>")
            .append(ai.done() > 0 ? " · ≈" + usd(tokens.usd() / ai.done()) + " за фичу" : "")
            .append('\n').append("Модель: ").append(Html.escape(system.get().aiModel()))
            .append('\n');
        List<StatsService.ChatSpend> spend = stats.spendByChat(buckets, 8);
        if (!spend.isEmpty()) {
          caption.append("\n💬 <b>Расход по чатам</b>\n");
          spend.forEach(c -> caption.append("• ").append(Html.escape(Html.truncate(c.name(), 32)))
              .append(" — ").append(usd(c.microUsd() / 1_000_000.0)).append(" · ")
              .append(ChartRenderer.format(c.tokens())).append(" ток. · ").append(c.requests())
              .append(" запр.\n"));
        }
        caption.append("\n<i>Тексты запросов не показываются.</i>");
        yield new Rendered(png, Html.truncate(caption.toString(), 1000));
      }
      case SYSTEM -> {
        SystemInfo info = system.get();
        StatsService.Series series = stats.series(period, buckets);
        byte[] png = ChartRenderer.timeline("Нагрузка", period.label() + " · входящие апдейты",
            series.labels(), List.of(new ChartRenderer.Panel("Апдейты", series.messages(), null)));
        Runtime rt = Runtime.getRuntime();
        long used = (rt.totalMemory() - rt.freeMemory()) / 1_048_576;
        int depth = 0;
        for (int q : info.queues()) {
          depth += q;
        }
        String caption = head
            + "🖥 Инстанс: <code>" + Html.escape(info.instance()) + "</code> · "
            + (info.leader() ? "👑 лидер" : "💤 резерв") + "\n"
            + "🧠 Heap: " + used + " / " + rt.maxMemory() / 1_048_576 + " МБ · потоков: "
            + ManagementFactory.getThreadMXBean().getThreadCount() + "\n"
            + "📥 Очереди воркеров: " + info.queues().length + " шт., в ожидании " + depth + "\n"
            + "☕ Java " + Runtime.version() + "\n" + uptime();
        yield new Rendered(png, caption);
      }
    };
  }

  static String usd(double value) {
    return value >= 1 ? String.format(java.util.Locale.ROOT, "$%.2f", value)
        : String.format(java.util.Locale.ROOT, "$%.4f", value);
  }

  private String uptime() {
    Duration up = Duration.between(collector.startedAt(), Instant.now());
    return "⏳ Аптайм: " + up.toDays() + "д " + up.toHoursPart() + "ч " + up.toMinutesPart() + "м";
  }

  private static String millis(long ms) {
    return ms >= 1000 ? String.format("%.1f с", ms / 1000.0) : ms + " мс";
  }

}
