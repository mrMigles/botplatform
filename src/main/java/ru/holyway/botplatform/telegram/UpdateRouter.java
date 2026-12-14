package ru.holyway.botplatform.telegram;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.bots.AbsSender;
import ru.holyway.botplatform.command.CommandRouter;
import ru.holyway.botplatform.runtime.ScriptRuntime;
import ru.holyway.botplatform.scripting.engine.ScriptEvent;
import ru.holyway.botplatform.stats.StatsCollector;
import ru.holyway.botplatform.storage.ChatInfoStore;
import ru.holyway.botplatform.telegram.ui.Telegram;

import java.time.Duration;
import java.time.Instant;

/** Update pipeline: bot commands and UI buttons first, then chat scripts. */
public class UpdateRouter implements UpdateHandler {

  private static final Logger LOGGER = LoggerFactory.getLogger(UpdateRouter.class);

  private final CommandRouter commands;
  private final ScriptRuntime runtime;
  private final StatsCollector stats;
  private final ChatInfoStore chats;
  /* chat titles are written at most every 10 minutes per chat */
  private final Cache<String, Boolean> recentlyTouched = Caffeine.newBuilder()
      .expireAfterWrite(Duration.ofMinutes(10)).maximumSize(100_000).build();

  private java.util.function.BiConsumer<String, Long> membershipChange = (chat, user) -> { };

  /** Joins and leaves reset cached membership right away (web access depends on it). */
  public void onMembershipChange(java.util.function.BiConsumer<String, Long> listener) {
    this.membershipChange = listener;
  }

  public UpdateRouter(CommandRouter commands, ScriptRuntime runtime, StatsCollector stats,
                      ChatInfoStore chats) {
    this.commands = commands;
    this.runtime = runtime;
    this.stats = stats;
    this.chats = chats;
  }

  @Override
  public void handle(Update update, AbsSender sender) {
    if (update.hasCallbackQuery()) {
      handleCallback(update.getCallbackQuery(), sender);
      return;
    }
    Message message = update.hasChannelPost() ? update.getChannelPost() : update.getMessage();
    if (message == null) {
      return;
    }
    TelegramMessageEntity entity = new TelegramMessageEntity(message, null, sender);
    String chatId = entity.getChatId();
    if (message.getNewChatMembers() != null) {
      message.getNewChatMembers().forEach(u -> membershipChange.accept(chatId, u.getId()));
    }
    if (message.getLeftChatMember() != null) {
      membershipChange.accept(chatId, message.getLeftChatMember().getId());
    }
    touch(message);
    stats.recordMessage(chatId);
    boolean consumed;
    try {
      consumed = commands.handleMessage(entity);
    } catch (Exception e) {
      LOGGER.error("Command handling failed", e);
      consumed = false;
    }
    if (!consumed) {
      runtime.dispatch(new ScriptEvent(ScriptEvent.Kind.MESSAGE, chatId, entity));
    }
  }

  private void handleCallback(CallbackQuery query, AbsSender sender) {
    if (commands.isOwnCallback(query)) {
      Message source = query.getMessage() instanceof Message m ? m : null;
      if (source != null && ru.holyway.botplatform.runtime.SentMessages.sentByScript(
          String.valueOf(source.getChatId()), source.getMessageId())) {
        // a script forged a bot menu button: never act on it with the presser's rights
        Telegram.answer(sender, query.getId(), "Кнопка недействительна", true);
        return;
      }
      commands.handleCallback(query, sender);
      return;
    }
    if (query.getData() != null && query.getData().startsWith("script:")) {
      Telegram.answer(sender, query.getId(), "Кнопка устарела — откройте /list", false);
      return;
    }
    if (!(query.getMessage() instanceof Message message)) {
      Telegram.answer(sender, query.getId(), null, false);
      return;
    }
    TelegramMessageEntity entity = new TelegramMessageEntity(message, query, sender);
    stats.recordMessage(entity.getChatId());
    runtime.dispatch(new ScriptEvent(ScriptEvent.Kind.CALLBACK, entity.getChatId(), entity));
    if (!entity.isCallbackAnswered()) {
      // scripts of v1 can not answer; without it the button keeps spinning for 15 seconds
      Telegram.answer(sender, query.getId(), null, false);
    }
  }

  private void touch(Message message) {
    String chatId = String.valueOf(message.getChatId());
    if (recentlyTouched.getIfPresent(chatId) != null) {
      return;
    }
    recentlyTouched.put(chatId, Boolean.TRUE);
    try {
      String title = message.getChat() == null ? null : message.getChat().getTitle();
      if (title == null && message.getChat() != null && message.getChat().isUserChat()) {
        title = message.getChat().getUserName() != null ? "@" + message.getChat().getUserName()
            : message.getChat().getFirstName();
      }
      chats.touch(chatId, title, message.getChat() == null ? null : message.getChat().getType(),
          Instant.now());
    } catch (Exception e) {
      LOGGER.debug("Could not update chat info: {}", e.getMessage());
    }
  }
}
