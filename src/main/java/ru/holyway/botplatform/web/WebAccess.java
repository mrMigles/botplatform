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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Authorization of the web editor. A user sees every chat where they are a member right now
 * (checked with Telegram, cached) and their private chat; bot admins see every chat. Changing a
 * script follows the same rules as in the chat: author, chat administrator, bot admin or
 * private chat.
 */
public class WebAccess {

  /** Telegram lookups for the chat list: parallel, but gentle with the Bot API rate limit. */
  private static final ExecutorService LOOKUPS = Executors.newFixedThreadPool(8, r -> {
    Thread t = new Thread(r, "web-access-lookup");
    t.setDaemon(true);
    return t;
  });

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

  /**
   * Every chat with scripts (or known to the bot) where the user is a member right now; bot
   * admins see all of them. Membership lookups run in parallel and are cached.
   */
  public List<ChatView> chats(WebUser user) {
    Set<String> ids = new LinkedHashSet<>(user.session().chats());
    ids.add(String.valueOf(user.id()));
    runtime.all().forEach(s -> ids.add(s.record().chatId()));
    chats.all().forEach(c -> ids.add(c.chatId()));
    boolean admin = isBotAdmin(user);
    List<CompletableFuture<ChatView>> views = new ArrayList<>();
    for (String id : ids) {
      views.add(CompletableFuture.supplyAsync(() -> view(user, id, admin), LOOKUPS));
    }
    List<ChatView> result = new ArrayList<>();
    for (CompletableFuture<ChatView> view : views) {
      ChatView v = view.join();
      if (v != null) {
        result.add(v);
      }
    }
    result.sort(Comparator.comparing(ChatView::scripts).reversed()
        .thenComparing(ChatView::title));
    return result;
  }

  private ChatView view(WebUser user, String id, boolean admin) {
    boolean own = id.equals(String.valueOf(user.id()));
    if (!admin && !own && !isMember(user, id)) {
      return null;
    }
    int scripts = runtime.list(id).size();
    if (own && scripts == 0 && !admin && !user.session().chats().contains(id)) {
      return null;
    }
    ChatInfo info = chats.find(id).orElse(null);
    String title = info == null || info.title() == null || info.title().isBlank()
        ? permissions.chatSummary(id).map(PermissionService.ChatSummary::title)
            .filter(t -> !t.isBlank()).orElse(id)
        : info.title();
    String type = info != null && info.type() != null ? info.type()
        : id.startsWith("-") ? "group" : "private";
    return new ChatView(id, own ? "Личный чат" : title, type, isChatAdmin(user, id), scripts);
  }

  /** Bot admins, the owner of a private chat and current members of a group. */
  public boolean canView(WebUser user, String chatId) {
    return isBotAdmin(user) || chatId.equals(String.valueOf(user.id())) || isMember(user, chatId);
  }

  private boolean isMember(WebUser user, String chatId) {
    return chatId.startsWith("-") && MEMBER.contains(permissions.memberStatus(chatId, user.id()));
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
