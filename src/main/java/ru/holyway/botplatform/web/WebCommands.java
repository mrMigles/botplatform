package ru.holyway.botplatform.web;

import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.bots.AbsSender;
import ru.holyway.botplatform.command.CallbackHandler;
import ru.holyway.botplatform.command.ChatCommand;
import ru.holyway.botplatform.command.CommandContext;
import ru.holyway.botplatform.telegram.ui.EditorLinks;
import ru.holyway.botplatform.telegram.ui.Html;
import ru.holyway.botplatform.telegram.ui.Keyboard;
import ru.holyway.botplatform.telegram.ui.Telegram;

import java.util.List;
import java.util.Set;

/**
 * /web and the "🛠 Открыть в редакторе" buttons: every person gets their own one-time login
 * link, delivered privately — a link posted in a group could be used by anyone first.
 * /web_logout revokes all sessions of the user.
 */
public class WebCommands implements CallbackHandler {

  static final String NOT_CONFIGURED =
      "🛠 Веб-редактор не настроен: задайте BOT_WEB_URL (публичный https адрес бота)";

  private final WebAuthService auth;

  public WebCommands(WebAuthService auth) {
    this.auth = auth;
  }

  /** Outcome of delivering a login link. */
  enum Delivery { IN_CHAT, PRIVATE, BLOCKED }

  Delivery deliver(AbsSender sender, String chatId, String chatTitle, boolean privateChat,
                   long userId, String userName, String redirect) {
    String token = auth.issueToken(userId, userName, chatId, redirect);
    Keyboard keyboard = Keyboard.create().url("🛠 Открыть редактор", auth.loginUrl(token));
    String text = "🛠 <b>Редактор скриптов</b>\nОдноразовая ссылка для входа, действует 10 минут. "
        + "Дальше вход сохранится на 30 дней. Не пересылайте её никому.";
    if (privateChat) {
      Telegram.send(sender, chatId, text, keyboard.build(), null);
      return Delivery.IN_CHAT;
    }
    Message sent = Telegram.send(sender, String.valueOf(userId), text + "\nЧат: <b>"
        + Html.escape(chatTitle == null ? chatId : chatTitle) + "</b>", keyboard.build(), null);
    return sent == null ? Delivery.BLOCKED : Delivery.PRIVATE;
  }

  public ChatCommand web() {
    return new ChatCommand() {
      @Override
      public List<String> names() {
        return List.of("web", "ide");
      }

      @Override
      public String description() {
        return "🛠 веб-редактор скриптов: подсветка, подсказки, тест-чат, ИИ";
      }

      @Override
      public void handle(CommandContext ctx) {
        if (!auth.configured()) {
          ctx.reply(NOT_CONFIGURED);
          return;
        }
        if (EditorLinks.loginButtons()) {
          // a login button signs in whoever taps it, so it can stay in the group
          ctx.reply("🛠 <b>Редактор скриптов</b>\nНажмите кнопку — редактор откроется сразу, вход "
                  + "через Telegram. Видны все чаты, где вы состоите.",
              Keyboard.create().editor("🛠 Открыть редактор", ctx.chatId(), null).build());
          return;
        }
        String name = ctx.message().getFrom() == null ? "user" : ctx.message().getFrom().getFirstName();
        String title = ctx.message().getChat() == null ? null : ctx.message().getChat().getTitle();
        switch (deliver(ctx.sender(), ctx.chatId(), title, ctx.isPrivate(), ctx.userId(), name,
            "chat=" + ctx.chatId())) {
          case PRIVATE -> ctx.reply("🔐 Ссылка для входа в редактор отправлена вам в личные сообщения");
          case BLOCKED -> ctx.reply("🔐 Не могу написать вам в личку. Откройте диалог с ботом, "
              + "нажмите Start и повторите /web здесь.");
          default -> { }
        }
      }
    };
  }

  /**
   * Deep link from the "login not confirmed" page: /start web_&lt;chat&gt;[_&lt;script&gt;] in the
   * private chat answers with a one-time link, no Telegram login confirmation involved.
   */
  public void startLink(CommandContext ctx) {
    if (!ctx.isPrivate()) {
      return;
    }
    if (!auth.configured()) {
      ctx.reply(NOT_CONFIGURED);
      return;
    }
    String[] parts = ctx.args().split("_");
    String chat = parts.length > 1 && parts[1].matches("-?\\d{1,20}") ? parts[1] : ctx.chatId();
    String redirect = "chat=" + chat;
    if (parts.length > 2 && parts[2].matches("[A-Za-z0-9]{1,20}")) {
      redirect += "&script=" + parts[2];
    }
    String name = ctx.message().getFrom() == null ? "user" : ctx.message().getFrom().getFirstName();
    deliver(ctx.sender(), ctx.chatId(), null, true, ctx.userId(), name, redirect);
  }

  public ChatCommand logout() {
    return new ChatCommand() {
      @Override
      public List<String> names() {
        return List.of("web_logout");
      }

      @Override
      public String description() {
        return "выйти из веб-редактора на всех устройствах";
      }

      @Override
      public void handle(CommandContext ctx) {
        long removed = auth.logoutEverywhere(ctx.userId());
        ctx.reply("🚪 Завершено веб-сессий: " + removed);
      }
    };
  }

  @Override
  public Set<String> prefixes() {
    return Set.of("web");
  }

  /** bp:web:c (chat), bp:web:s:&lt;scriptId&gt; (script). */
  @Override
  public void handle(CallbackQuery query, Message message, String[] parts, AbsSender sender) {
    if (!auth.configured()) {
      Telegram.answer(sender, query.getId(), NOT_CONFIGURED, true);
      return;
    }
    String chatId = String.valueOf(message.getChatId());
    String redirect = "chat=" + chatId;
    if (parts.length > 3 && "s".equals(parts[2]) && parts[3].matches("[A-Za-z0-9]{1,20}")) {
      redirect += "&script=" + parts[3];
    }
    boolean privateChat = message.getChat() != null && message.getChat().isUserChat();
    Delivery delivery = deliver(sender, chatId, message.getChat() == null ? null
            : message.getChat().getTitle(), privateChat, query.getFrom().getId(),
        query.getFrom().getFirstName(), redirect);
    switch (delivery) {
      case PRIVATE -> Telegram.answer(sender, query.getId(),
          "🔐 Ссылка для входа отправлена вам в личку", false);
      case BLOCKED -> Telegram.answer(sender, query.getId(), "Не могу написать вам в личку: "
          + "откройте диалог с ботом, нажмите Start и нажмите кнопку ещё раз", true);
      default -> Telegram.answer(sender, query.getId(), "Ссылка ниже 👇", false);
    }
  }
}
