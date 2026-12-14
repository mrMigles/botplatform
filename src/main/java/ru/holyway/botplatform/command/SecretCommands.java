package ru.holyway.botplatform.command;

import ru.holyway.botplatform.runtime.PermissionService;
import ru.holyway.botplatform.storage.SecretStore;
import ru.holyway.botplatform.telegram.ui.Html;
import ru.holyway.botplatform.telegram.ui.Keyboard;
import ru.holyway.botplatform.telegram.ui.Telegram;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code /put "NAME" "VALUE"} and {@code /get}. Secrets are read by scripts via
 * {@code secret.get("NAME")} (v1) or {@code secrets.get("NAME")} (v2).
 */
public class SecretCommands {

  /** Same syntax as before: {@code /put "key" "value"}; an empty value removes the secret. */
  static final Pattern PUT = Pattern.compile("^/put(?:@\\w+)?\\s+\"(.*?)\"\\s+\"(.*)\"\\s*$",
      Pattern.DOTALL);

  private final SecretStore secrets;
  private final PermissionService permissions;

  public SecretCommands(SecretStore secrets, PermissionService permissions) {
    this.secrets = secrets;
    this.permissions = permissions;
  }

  public ChatCommand put() {
    return ScriptCommands.simple("put", "сохранить секрет: /put \"ИМЯ\" \"ЗНАЧЕНИЕ\"", ctx -> {
      Matcher m = PUT.matcher(ctx.message().getText());
      if (!m.matches()) {
        ctx.reply("Формат: <code>/put \"ИМЯ\" \"ЗНАЧЕНИЕ\"</code> (пустое значение удаляет)");
        return;
      }
      if (!ctx.isPrivate() && !permissions.isChatAdmin(ctx.chatId(), ctx.userId())) {
        ctx.reply("Секреты чата может менять только администратор. Личные секреты сохраняйте в "
            + "личке с ботом — они доступны вашим скриптам в любом чате.");
        return;
      }
      String key = m.group(1);
      String value = m.group(2).isEmpty() ? null : m.group(2);
      secrets.put(ctx.chatId(), key, value);
      // the message contains the secret itself: do not leave it in the chat history
      Telegram.delete(ctx.sender(), ctx.chatId(), ctx.message().getMessageId());
      ctx.send(value == null ? "🗑 Секрет " + Html.code(key) + " удалён"
          : "🔐 Сохранено: secret[" + Html.code(key) + "] = " + Html.code(mask(value)), null);
    });
  }

  public ChatCommand get() {
    return new ChatCommand() {
      @Override
      public List<String> names() {
        return List.of("get", "secrets");
      }

      @Override
      public String description() {
        return "список секретов чата (значения скрыты)";
      }

      @Override
      public void handle(CommandContext ctx) {
        Map<String, String> all = secrets.list(ctx.chatId());
        StringBuilder text = new StringBuilder("🔐 <b>Секреты чата</b>\n\n");
        if (all.isEmpty()) {
          text.append("Пусто. Добавить: <code>/put \"ИМЯ\" \"ЗНАЧЕНИЕ\"</code>");
        }
        all.forEach((k, v) -> text.append("• ").append(Html.code(k)).append(" = ")
            .append(Html.code(mask(v))).append('\n'));
        ctx.send(text.toString(), Keyboard.create().button("Скрыть", "bp:x").build());
      }
    };
  }

  /** Values are never shown in full: anyone in the chat could read API tokens. */
  static String mask(String value) {
    if (value == null) {
      return "";
    }
    if (value.length() <= 4) {
      return "****";
    }
    return value.substring(0, 2) + "****" + value.substring(value.length() - 2);
  }
}
