package ru.holyway.botplatform.ai;

import ru.holyway.botplatform.command.ChatCommand;
import ru.holyway.botplatform.command.CommandContext;

import java.util.List;

/** Only the configured Telegram user may spend the larger generation budget. */
record AiMaxCommand(long ownerId, LlmClient client, AiAgentService agent) implements ChatCommand {
  @Override
  public List<String> names() {
    return List.of("aimax");
  }

  @Override
  public String description() {
    return null;
  }

  @Override
  public void handle(CommandContext ctx) {
    if (ownerId <= 0 || ctx.userId() != ownerId || ctx.message().getSenderChat() != null) {
      return;
    }
    if (client == null) {
      ctx.reply("Задайте AI_MAX_MODEL и проверьте настройки провайдера ИИ.");
    } else if (ctx.args().isBlank()) {
      ctx.reply("Добавьте описание задачи после /aimax.");
    } else {
      agent.handle(ctx, client);
    }
  }
}
