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

/** Who may do what. Telegram lookups are cached: admin lists rarely change. */
public class PermissionService {

  private static final Logger LOGGER = LoggerFactory.getLogger(PermissionService.class);

  private final Supplier<AbsSender> sender;
  private final Set<Long> botAdmins;
  private final Cache<String, Set<Long>> chatAdmins = Caffeine.newBuilder()
      .expireAfterWrite(Duration.ofMinutes(2)).maximumSize(10_000).build();
  private final Cache<String, String> memberStatus = Caffeine.newBuilder()
      .expireAfterWrite(Duration.ofMinutes(10)).maximumSize(50_000).build();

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

  /** Private chats: the user owns the chat. Groups: Telegram administrators. */
  public boolean isChatAdmin(String chatId, long userId) {
    if (chatId.equals(String.valueOf(userId)) || isBotAdmin(userId)) {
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
        return sender.get().execute(GetChatMember.builder().chatId(chatId).userId(userId).build())
            .getStatus();
      } catch (Exception e) {
        return "unknown";
      }
    });
  }

  public void invalidate(String chatId) {
    chatAdmins.invalidate(chatId);
  }
}
