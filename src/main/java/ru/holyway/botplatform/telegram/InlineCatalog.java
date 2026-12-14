package ru.holyway.botplatform.telegram;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.meta.api.methods.AnswerInlineQuery;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.inlinequery.inputmessagecontent.InputTextMessageContent;
import org.telegram.telegrambots.meta.api.objects.inlinequery.result.InlineQueryResult;
import org.telegram.telegrambots.meta.api.objects.inlinequery.result.InlineQueryResultArticle;
import org.telegram.telegrambots.meta.bots.AbsSender;
import ru.holyway.botplatform.scripting.ExamplesCatalog;

import java.util.List;
import java.util.function.Consumer;

/** "@bot текст" in any chat: pick a ready-made script and send it to install. */
public class InlineCatalog implements Consumer<Update> {

  private static final Logger LOGGER = LoggerFactory.getLogger(InlineCatalog.class);

  private final ExamplesCatalog examples;
  private final AbsSender sender;

  public InlineCatalog(ExamplesCatalog examples, AbsSender sender) {
    this.examples = examples;
    this.sender = sender;
  }

  @Override
  public void accept(Update update) {
    String query = update.getInlineQuery().getQuery();
    List<InlineQueryResult> results = examples.search(query).stream().limit(50)
        .map(e -> (InlineQueryResult) InlineQueryResultArticle.builder()
            .id(e.id())
            .title(e.title() + ("js".equals(e.engine()) ? " · JS" : " · v1"))
            .description(e.description())
            .inputMessageContent(InputTextMessageContent.builder()
                .messageText(e.chatText().length() > 4000 ? e.chatText().substring(0, 4000)
                    : e.chatText()).build())
            .build())
        .toList();
    try {
      sender.execute(AnswerInlineQuery.builder().inlineQueryId(update.getInlineQuery().getId())
          .results(results).cacheTime(300).build());
    } catch (Exception e) {
      LOGGER.warn("Inline answer failed: {}", e.getMessage());
    }
  }
}
