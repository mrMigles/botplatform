package ru.holyway.botplatform.scripting;

import org.telegram.telegrambots.meta.bots.AbsSender;
import ru.holyway.botplatform.scripting.entity.ForwardScriptEntity;
import ru.holyway.botplatform.scripting.entity.MessageScriptEntity;
import ru.holyway.botplatform.scripting.entity.ReplyScriptEntity;

import java.util.HashMap;
import java.util.Map;

/** State of a single script execution. Never shared between executions or threads. */
public class ScriptContext {

  private static final int DEFAULT_MAX_ACTIONS = 50;

  private final Map<String, String> contextMap = new HashMap<>();

  public MessageScriptEntity message = new MessageScriptEntity();

  public Script script;

  public TelegramScriptEntity telegram = new TelegramScriptEntity();

  public ReplyScriptEntity reply = new ReplyScriptEntity();

  ForwardScriptEntity forward = new ForwardScriptEntity();

  private ScriptServices services;

  private int actions;

  public ScriptContext() {
  }

  public ScriptContext(MessageScriptEntity message, TelegramScriptEntity telegram, Script script) {
    this.message = message;
    this.telegram = telegram;
    this.script = script;
  }

  public ScriptContext withServices(ScriptServices services) {
    this.services = services;
    return this;
  }

  public ScriptServices services() {
    if (services == null) {
      throw new IllegalStateException("Script services are not available");
    }
    return services;
  }

  public boolean hasServices() {
    return services != null;
  }

  /**
   * Telegram API access for DSL actions. Every call counts as one action, so a script can not
   * flood a chat (loops, retries) beyond the configured budget.
   */
  public AbsSender sender() {
    int max = services != null ? services.maxActionsPerExecution() : DEFAULT_MAX_ACTIONS;
    if (++actions > max) {
      throw new ScriptLimitException("Превышен лимит действий за одно выполнение (" + max + ")");
    }
    return message.messageEntity.getSender();
  }

  /** Guards actions that target another chat (see {@link ScriptServices#checkChatAccess}). */
  public void checkChatAccess(String targetChatId, boolean admin) {
    String current = message.messageEntity.getChatId();
    if (targetChatId == null || targetChatId.equals(current)) {
      return;
    }
    long owner = script != null ? script.getOwner() : 0;
    if (services == null) {
      throw new SecurityException("Действия в других чатах недоступны");
    }
    services.checkChatAccess(current, owner, targetChatId, admin);
  }

  /**
   * Admin actions in the script's own chat (delete/edit a message the scripts did not send,
   * rename the chat) need an administrator author. Other chats: {@link #checkChatAccess}.
   */
  public void checkOwnChatAdmin(String chatId, Integer messageId) {
    String current = message.messageEntity.getChatId();
    if (chatId == null || !chatId.equals(current)) {
      return;
    }
    if (messageId != null
        && ru.holyway.botplatform.runtime.SentMessages.sentByScript(chatId, messageId)) {
      return;
    }
    long owner = script != null ? script.getOwner() : 0;
    if (services == null) {
      if (owner == 0) {
        return; // legacy unit tests and tools without services
      }
      throw new SecurityException("Действие доступно только скриптам администраторов чата");
    }
    services.checkOwnChatAdmin(current, owner, script != null ? script.getStringScript() : null);
  }

  public int actionsUsed() {
    return actions;
  }

  public String getContextValue(String key) {
    return contextMap.get(key);
  }

  public void setContextValue(String key, String value) {
    contextMap.put(key, value);
  }

  /** Id of a message the script just sent; remembered (with its real chat) for /who. */
  public String sentId(org.telegram.telegrambots.meta.api.objects.Message sent) {
    if (sent.getChatId() != null && sent.getMessageId() != null) {
      ru.holyway.botplatform.runtime.SentMessages.record(String.valueOf(sent.getChatId()),
          sent.getMessageId());
    }
    return String.valueOf(sent.getMessageId());
  }

}
