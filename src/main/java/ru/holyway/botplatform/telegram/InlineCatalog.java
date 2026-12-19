package ru.holyway.botplatform.telegram;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.meta.api.methods.AnswerInlineQuery;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.inlinequery.inputmessagecontent.InputTextMessageContent;
import org.telegram.telegrambots.meta.api.objects.inlinequery.result.InlineQueryResult;
import org.telegram.telegrambots.meta.api.objects.inlinequery.result.InlineQueryResultArticle;
import org.telegram.telegrambots.meta.bots.AbsSender;
import ru.holyway.botplatform.command.ChatCommand;
import ru.holyway.botplatform.command.CommandContext;
import ru.holyway.botplatform.command.ScriptViews;
import ru.holyway.botplatform.runtime.ScriptRuntime;
import ru.holyway.botplatform.scripting.ScriptCatalog;

import java.util.List;
import java.util.function.Consumer;

/** "@bot текст" in any chat: pick a ready-made script and send it to install. */
public class InlineCatalog implements Consumer<Update>, ChatCommand {

  private static final Logger LOGGER = LoggerFactory.getLogger(InlineCatalog.class);

  private final ScriptCatalog catalog;
  private final AbsSender sender;
  private final ScriptRuntime runtime;
  private final ScriptViews views;
  private final String username;

  public InlineCatalog(ScriptCatalog catalog, AbsSender sender, ScriptRuntime runtime,
                       ScriptViews views, String username) {
    this.catalog = catalog;
    this.sender = sender;
    this.runtime = runtime;
    this.views = views;
    this.username = username;
  }

  public List<String> names() {
    return List.of("bp_install");
  }

  public String description() {
    return null;
  }

  /** Resolve the exact selected revision as the sender, even for code too large for Telegram. */
  public void handle(CommandContext ctx) throws Exception {
    String[] args = ctx.args().split("\\s+", 3);
    var entry = args.length < 2 ? null : catalog.find(ctx.userId(), args[0])
        .filter(e -> e.revision().equals(args[1])).orElse(null);
    if (entry == null) {
      ctx.reply("Скрипт изменён или недоступен. Выберите его в каталоге ещё раз.");
      return;
    }
    var installed = runtime.create(ctx.chatId(), entry.engine(), entry.source(), ctx.userId(),
        null, entry.title(), entry.originFor(ctx.userId()));
    ctx.reply(views.card(installed, null), ScriptViews.cardKeyboard(installed, false).build());
  }

  @Override
  public void accept(Update update) {
    var request = update.getInlineQuery();
    var matches = catalog.search(request.getFrom().getId(), request.getQuery());
    String offset = request.getOffset();
    int start = offset != null && offset.matches("[0-9]{1,8}") ? Integer.parseInt(offset) : 0;
    List<InlineQueryResult> results = matches.stream().skip(start).limit(50)
        .map(e -> (InlineQueryResult) InlineQueryResultArticle.builder()
            .id(e.revision())
            .title((e.personal() ? "★ " : "") + e.title()
                + ("js".equals(e.engine()) ? " · JS" : " · v1"))
            .description(e.description())
            .inputMessageContent(InputTextMessageContent.builder()
                .messageText("/bp_install@" + username + " " + e.id() + " " + e.revision()
                    + "\n" + e.title()).build())
            .build())
        .toList();
    try {
      sender.execute(AnswerInlineQuery.builder().inlineQueryId(update.getInlineQuery().getId())
          .results(results).isPersonal(true).cacheTime(0)
          .nextOffset(start + 50 < matches.size() ? String.valueOf(start + 50) : "").build());
    } catch (Exception e) {
      LOGGER.warn("Inline answer failed: {}", e.getMessage());
    }
  }
}
