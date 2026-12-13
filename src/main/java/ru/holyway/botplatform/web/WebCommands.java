package ru.holyway.botplatform.web;

import org.telegram.telegrambots.meta.api.objects.Message;
import ru.holyway.botplatform.command.ChatCommand;
import ru.holyway.botplatform.command.CommandContext;
import ru.holyway.botplatform.telegram.ui.Keyboard;
import ru.holyway.botplatform.telegram.ui.Telegram;

import java.util.List;

/** /web gives a one-time login link to the web editor, /web_logout revokes all sessions. */
public class WebCommands {

  private final WebAuthService auth;

  public WebCommands(WebAuthService auth) {
    this.auth = auth;
  }

  public ChatCommand web() {
    return new ChatCommand() {
      @Override
      public List<String> names() {
        return List.of("web", "ide");
      }

      @Override
      public String description() {
        return "🛠 веб-редактор скриптов (вход по одноразовой ссылке)";
      }

      @Override
      public void handle(CommandContext ctx) {
        if (!auth.configured()) {
          ctx.reply("🛠 Веб-редактор не настроен: задайте BOT_WEB_URL (публичный https адрес бота)");
          return;
        }
        String name = ctx.message().getFrom() == null ? "user"
            : ctx.message().getFrom().getFirstName();
        String token = auth.issueToken(ctx.userId(), name, ctx.chatId());
        Keyboard keyboard = Keyboard.create().url("🛠 Открыть редактор", auth.loginUrl(token));
        String text = "🛠 <b>Редактор скриптов</b>\nОдноразовая ссылка для входа, действует 10 минут."
            + " Дальше вход сохранится на 30 дней. Не пересылайте её никому.";
        if (ctx.isPrivate()) {
          ctx.reply(text, keyboard.build());
          return;
        }
        // a link in a group could be clicked by anyone: deliver it privately
        Message sent = Telegram.send(ctx.sender(), String.valueOf(ctx.userId()),
            text + "\nЧат: <b>" + ru.holyway.botplatform.telegram.ui.Html.escape(
                ctx.message().getChat().getTitle()) + "</b>", keyboard.build(), null);
        if (sent == null) {
          ctx.reply("🔐 Не могу написать вам в личку. Откройте диалог с ботом, нажмите Start и "
              + "повторите /web здесь.");
        } else {
          ctx.reply("🔐 Ссылка для входа в редактор отправлена вам в личные сообщения");
        }
      }
    };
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
}
