package ru.holyway.botplatform.web;

import ru.holyway.botplatform.runtime.PermissionService;
import ru.holyway.botplatform.runtime.ScriptRuntime;
import ru.holyway.botplatform.runtime.ScriptRuntime.LoadedScript;
import ru.holyway.botplatform.storage.ChatInfo;
import ru.holyway.botplatform.storage.ChatInfoStore;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Authorization of the web editor. A user sees the chats where they opened /web (and the bot
 * admins see every chat), but only while they are still members; changing a script follows
 * the same rules as in the chat: author, chat administrator, bot admin or private chat.
 */
public class WebAccess {

  private static final Set<String> MEMBER = Set.of("creator", "administrator", "member",
      "restricted");

  public record ChatView(String id, String title, String type, boolean admin, int scripts) {
  }

  private final PermissionService permissions;
  private final ChatInfoStore chats;
  private final ScriptRuntime runtime;
  private final boolean trustAll;

  /** @param trustAll local development only: skip Telegram membership checks */
  public WebAccess(PermissionService permissions, ChatInfoStore chats, ScriptRuntime runtime,
                   boolean trustAll) {
    this.permissions = permissions;
    this.chats = chats;
    this.runtime = runtime;
    this.trustAll = trustAll;
  }

  public boolean isBotAdmin(WebUser user) {
    return trustAll || permissions.isBotAdmin(user.id());
  }

  public List<ChatView> chats(WebUser user) {
    Set<String> ids = new LinkedHashSet<>(user.session().chats());
    if (isBotAdmin(user)) {
      chats.all().forEach(c -> ids.add(c.chatId()));
      runtime.all().forEach(s -> ids.add(s.record().chatId()));
    }
    List<ChatView> result = new ArrayList<>();
    for (String id : ids) {
      if (!canView(user, id)) {
        continue;
      }
      ChatInfo info = chats.find(id).orElse(null);
      String title = info == null ? id : info.displayName();
      String type = info == null ? (id.startsWith("-") ? "group" : "private") : info.type();
      result.add(new ChatView(id, id.equals(String.valueOf(user.id())) ? "Личный чат" : title,
          type, isChatAdmin(user, id), runtime.list(id).size()));
    }
    result.sort(Comparator.comparing(ChatView::scripts).reversed()
        .thenComparing(ChatView::title));
    return result;
  }

  public boolean canView(WebUser user, String chatId) {
    if (isBotAdmin(user) || chatId.equals(String.valueOf(user.id()))) {
      return true;
    }
    return user.session().chats().contains(chatId)
        && MEMBER.contains(permissions.memberStatus(chatId, user.id()));
  }

  public boolean isChatAdmin(WebUser user, String chatId) {
    return isBotAdmin(user) || permissions.isChatAdmin(chatId, user.id());
  }

  public boolean canManage(WebUser user, LoadedScript script) {
    String chatId = script.record().chatId();
    long owner = script.record().ownerId();
    return canView(user, chatId) && (owner == 0 || owner == user.id()
        || isChatAdmin(user, chatId));
  }
}
