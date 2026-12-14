package ru.holyway.botplatform.runtime;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatAdministrators;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMember;
import org.telegram.telegrambots.meta.bots.AbsSender;
import ru.holyway.botplatform.config.BotProperties;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Who may do what. Telegram answers are cached for 30 seconds only, so losing admin rights or
 * leaving a chat takes effect almost at once (joins and leaves reset the cache immediately).
 * Any lookup failure means "no".
 */
public class PermissionService {

  private static final Logger LOGGER = LoggerFactory.getLogger(PermissionService.class);

  private final Supplier<AbsSender> sender;
  private final Set<Long> botAdmins;
  private final Cache<String, Set<Long>> chatAdmins = Caffeine.newBuilder()
      .expireAfterWrite(Duration.ofSeconds(30)).maximumSize(10_000).build();
  private final Cache<String, String> memberStatus = Caffeine.newBuilder()
      .expireAfterWrite(Duration.ofSeconds(30)).maximumSize(50_000).build();

  public PermissionService(Supplier<AbsSender> sender, BotProperties properties) {
    this.sender = sender;
    this.botAdmins = properties.adminIds();
  }

  public boolean isBotAdmin(long userId) {
    return botAdmins.contains(userId);
  }

  public boolean botAdminsConfigured() {
    return !botAdmins.isEmpty();
  }

  /**
   * Private chats: the user owns the chat. Groups: Telegram administrators only. Being a bot
   * admin gives no rights inside chats (only bot-wide features such as /stats).
   */
  public boolean isChatAdmin(String chatId, long userId) {
    if (chatId.equals(String.valueOf(userId))) {
      return true;
    }
    Set<Long> admins = chatAdmins.get(chatId, id -> {
      try {
        List<ChatMember> members = sender.get().execute(
            GetChatAdministrators.builder().chatId(id).build());
        return members.stream().map(m -> m.getUser().getId())
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
      } catch (Exception e) {
        LOGGER.warn("Could not load administrators of {}: {}", id, e.getMessage());
        return Set.of();
      }
    });
    return admins.contains(userId);
  }

  /** Membership status of a user in a chat: creator, administrator, member, left, kicked... */
  public String memberStatus(String chatId, long userId) {
    return memberStatus.get(chatId + "|" + userId, k -> {
      try {
        ChatMember member = sender.get().execute(
            GetChatMember.builder().chatId(chatId).userId(userId).build());
        if (member instanceof org.telegram.telegrambots.meta.api.objects.chatmember
            .ChatMemberRestricted restricted && !Boolean.TRUE.equals(restricted.getIsMember())) {
          return "left"; // restricted users who already left the chat
        }
        return member.getStatus();
      } catch (Exception e) {
        return "unknown";
      }
    });
  }

  /** Title and type of a chat as Telegram reports them now (cached for an hour). */
  public record ChatSummary(String title, String type) {
  }

  private final Cache<String, java.util.Optional<ChatSummary>> chatSummaries = Caffeine.newBuilder()
      .expireAfterWrite(Duration.ofHours(1)).maximumSize(10_000).build();

  public java.util.Optional<ChatSummary> chatSummary(String chatId) {
    return chatSummaries.get(chatId, id -> {
      try {
        var chat = sender.get().execute(
            org.telegram.telegrambots.meta.api.methods.groupadministration.GetChat.builder()
                .chatId(id).build());
        String title = chat.getTitle() != null ? chat.getTitle()
            : java.util.stream.Stream.of(chat.getFirstName(), chat.getLastName())
                .filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.joining(" "));
        return java.util.Optional.of(new ChatSummary(title, chat.getType()));
      } catch (Exception e) {
        return java.util.Optional.empty();
      }
    });
  }

  public void invalidate(String chatId) {
    chatAdmins.invalidate(chatId);
  }

  public void invalidateMember(String chatId, long userId) {
    memberStatus.invalidate(chatId + "|" + userId);
    chatAdmins.invalidate(chatId);
  }
}
