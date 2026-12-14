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
 * Authorization of the web editor. Everybody, bot admins included, sees only the chats where they
 * are a member right now (checked with Telegram, cached for seconds) and their own private chat.
 * Inside a chat, its Telegram administrators see and manage every script; other members, bot
 * admins included, see and manage only scripts they wrote, and may create new ones.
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
   * Every chat with scripts (or known to the bot) where the user is a member right now.
   * Membership lookups run in parallel and are cached.
   */
  public List<ChatView> chats(WebUser user) {
    Set<String> ids = new LinkedHashSet<>(user.session().chats());
    ids.add(String.valueOf(user.id()));
    runtime.all().forEach(s -> ids.add(s.record().chatId()));
    chats.all().forEach(c -> ids.add(c.chatId()));
    List<CompletableFuture<ChatView>> views = new ArrayList<>();
    for (String id : ids) {
      if (!canonicalChatId(id)) {
        continue;
      }
      views.add(CompletableFuture.supplyAsync(() -> view(user, id), LOOKUPS));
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

  private ChatView view(WebUser user, String id) {
    boolean own = id.equals(String.valueOf(user.id()));
    if (!canView(user, id)) {
      return null;
    }
    boolean chatAdmin = isChatAdmin(user, id);
    int scripts = chatAdmin ? runtime.list(id).size()
        : (int) runtime.list(id).stream().filter(s -> s.record().ownerId() == user.id()).count();
    if (own && scripts == 0 && !user.session().chats().contains(id)) {
      return null;
    }
    ChatInfo info = chats.find(id).orElse(null);
    String title = info == null || info.title() == null || info.title().isBlank()
        ? permissions.chatSummary(id).map(PermissionService.ChatSummary::title)
            .filter(t -> !t.isBlank()).orElse(id)
        : info.title();
    String type = info != null && info.type() != null ? info.type()
        : id.startsWith("-") ? "group" : "private";
    return new ChatView(id, own ? "Личный чат" : title, type, chatAdmin, scripts);
  }

  /**
   * The owner of a private chat and current members of a group. Being a bot admin does not open
   * chats the admin is not in.
   */
  public boolean canView(WebUser user, String chatId) {
    if (!canonicalChatId(chatId)) {
      return false;
    }
    return trustAll || chatId.equals(String.valueOf(user.id())) || isMember(user, chatId);
  }

  /**
   * Only the exact form Telegram uses ("-100123", "42"): "+42", "042" or " 42" name the same
   * chat for Telegram but would be a different chat for the scripts, stats and limits.
   */
  public static boolean canonicalChatId(String chatId) {
    if (chatId == null || !chatId.matches("-?[1-9]\\d{0,19}")) {
      return false;
    }
    try {
      return String.valueOf(Long.parseLong(chatId)).equals(chatId);
    } catch (NumberFormatException e) {
      return false;
    }
  }

  private boolean isMember(WebUser user, String chatId) {
    return chatId.startsWith("-") && MEMBER.contains(permissions.memberStatus(chatId, user.id()));
  }

  /** Full view of a chat the user can open: Telegram administrators, private chat, bot admins. */
  public boolean isChatAdmin(WebUser user, String chatId) {
    return canView(user, chatId)
        && (trustAll || permissions.isChatAdmin(chatId, user.id()));
  }

  /**
   * The whole chat (every script, all errors, chat secrets in the test chat) is visible to chat
   * administrators and bot admins; other members see and change only their own scripts.
   */
  public boolean canSee(WebUser user, LoadedScript script) {
    String chatId = script.record().chatId();
    return canView(user, chatId)
        && (script.record().ownerId() == user.id() || isChatAdmin(user, chatId));
  }

  public boolean canManage(WebUser user, LoadedScript script) {
    return canSee(user, script);
  }
}
