package ru.holyway.botplatform.ai;

import ru.holyway.botplatform.command.ChatCommand;
import ru.holyway.botplatform.command.CommandContext;
import ru.holyway.botplatform.runtime.PermissionService;

import java.util.List;

/** Use the same bot-wide access check as /stats, independent of chat roles. */
record AiMaxCommand(PermissionService permissions, LlmClient client, AiAgentService agent)
    implements ChatCommand {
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
    if (ctx.message().getSenderChat() != null || !permissions.isBotAdmin(ctx.userId())) {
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
