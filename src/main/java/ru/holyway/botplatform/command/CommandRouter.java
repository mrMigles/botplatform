package ru.holyway.botplatform.command;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.meta.api.methods.commands.SetMyCommands;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.commands.BotCommand;
import org.telegram.telegrambots.meta.bots.AbsSender;
import ru.holyway.botplatform.telegram.TelegramMessageEntity;
import ru.holyway.botplatform.telegram.ui.Html;
import ru.holyway.botplatform.telegram.ui.Telegram;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Routes bot commands and the bot's own UI buttons. */
public class CommandRouter {

  private static final Logger LOGGER = LoggerFactory.getLogger(CommandRouter.class);
  public static final String CALLBACK_PREFIX = "bp:";

  private final String botUsername;
  private final Map<String, ChatCommand> commands = new LinkedHashMap<>();
  private final Map<String, CallbackHandler> callbacks = new HashMap<>();
  private ScriptCommands scriptCommands;
  /** Deep links: "/start &lt;prefix&gt;..." in a private chat goes to the handler of the prefix. */
  private final Map<String, java.util.function.Consumer<CommandContext>> startHandlers =
      new HashMap<>();

  public CommandRouter(String botUsername) {
    this.botUsername = botUsername == null ? "" : botUsername;
  }

  public CommandRouter register(ChatCommand command) {
    command.names().forEach(name -> commands.put(name.toLowerCase(Locale.ROOT), command));
    if (command instanceof CallbackHandler handler) {
      registerCallbacks(handler);
    }
    return this;
  }

  public CommandRouter registerStart(String prefix,
                                     java.util.function.Consumer<CommandContext> handler) {
    startHandlers.put(prefix, handler);
    return this;
  }

  public CommandRouter registerCallbacks(CallbackHandler handler) {
    handler.prefixes().forEach(prefix -> callbacks.put(prefix, handler));
    return this;
  }

  public CommandRouter scriptCommands(ScriptCommands scriptCommands) {
    this.scriptCommands = scriptCommands;
    registerCallbacks(scriptCommands);
    return this;
  }

  /** Parsed "/name@bot args". */
  record Parsed(String name, String args, boolean forUs) {
  }

  static Parsed parse(String text, String botUsername) {
    if (text == null || !text.startsWith("/") || text.length() < 2) {
      return null;
    }
    int end = 1;
    while (end < text.length() && !Character.isWhitespace(text.charAt(end))) {
      end++;
    }
    String token = text.substring(1, end);
    String args = end < text.length() ? text.substring(end + 1) : "";
    boolean forUs = true;
    int at = token.indexOf('@');
    if (at >= 0) {
      String target = token.substring(at + 1);
      forUs = botUsername.isEmpty() || target.equalsIgnoreCase(botUsername);
      token = token.substring(0, at);
    }
    return new Parsed(token.toLowerCase(Locale.ROOT), args, forUs);
  }

  /** @return true when the message must not be passed to chat scripts */
  public boolean handleMessage(TelegramMessageEntity entity) {
    String text = entity.getText();
    Parsed parsed = parse(text, botUsername);
    if (parsed != null && parsed.forUs()) {
      if ("start".equals(parsed.name()) && !parsed.args().isBlank()) {
        String prefix = parsed.args().strip().split("_", 2)[0];
        java.util.function.Consumer<CommandContext> start = startHandlers.get(prefix);
        if (start != null) {
          CommandContext ctx = new CommandContext(entity, parsed.name(), parsed.args().strip());
          try {
            start.accept(ctx);
          } catch (Exception e) {
            LOGGER.error("Deep link /start {} failed", parsed.args(), e);
          }
          return true;
        }
      }
      ChatCommand command = commands.get(parsed.name());
      if (command != null) {
        CommandContext ctx = new CommandContext(entity, parsed.name(), parsed.args());
        try {
          command.handle(ctx);
        } catch (Exception e) {
          LOGGER.error("Command /{} failed", parsed.name(), e);
          ctx.reply("😵 Ошибка: " + Html.escape(String.valueOf(e.getMessage())));
        }
        return command.consumes();
      }
    }
    return scriptCommands != null && parsed == null && scriptCommands.handleText(entity);
  }

  public boolean isOwnCallback(CallbackQuery query) {
    return query.getData() != null && query.getData().startsWith(CALLBACK_PREFIX);
  }

  public void handleCallback(CallbackQuery query, AbsSender sender) {
    Message message = query.getMessage() instanceof Message m ? m : null;
    String[] parts = query.getData().split(":", -1);
    CallbackHandler handler = parts.length > 1 ? callbacks.get(parts[1]) : null;
    if (handler == null || message == null) {
      Telegram.answer(sender, query.getId(), "Кнопка устарела", false);
      return;
    }
    try {
      handler.handle(query, message, parts, sender);
    } catch (Exception e) {
      LOGGER.error("Callback {} failed", query.getData(), e);
      Telegram.answer(sender, query.getId(), "Ошибка: " + e.getMessage(), true);
      return;
    }
    // stop the button spinner; a second answer is ignored by Telegram
    Telegram.answer(sender, query.getId(), null, false);
  }

  /** Command list for /help. */
  public String describe() {
    StringBuilder text = new StringBuilder("<b>Команды</b>\n");
    for (ChatCommand command : distinct()) {
      if (command.description() != null) {
        text.append("/").append(command.names().get(0)).append(" — ")
            .append(Html.escape(command.description())).append('\n');
      }
    }
    return text.toString();
  }

  /** Publishes the command menu in Telegram clients. */
  public void publishMenu(AbsSender sender) {
    List<BotCommand> menu = new ArrayList<>();
    for (ChatCommand command : distinct()) {
      if (command.description() != null) {
        menu.add(new BotCommand(command.names().get(0),
            Html.truncate(command.description(), 250)));
      }
    }
    try {
      sender.execute(SetMyCommands.builder().commands(menu).build());
    } catch (Exception e) {
      LOGGER.warn("Could not publish command menu: {}", e.getMessage());
    }
  }

  private List<ChatCommand> distinct() {
    return commands.values().stream().distinct().toList();
  }
}
