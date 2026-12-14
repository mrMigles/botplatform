package ru.holyway.botplatform.storage.memory;

import ru.holyway.botplatform.storage.WebAuthStore;

import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class MemoryWebAuthStore implements WebAuthStore {

  private final Map<String, LoginToken> tokens = new ConcurrentHashMap<>();
  private final Map<String, Session> sessions = new ConcurrentHashMap<>();

  @Override
  public void saveToken(String hash, LoginToken token) {
    tokens.put(hash, token);
  }

  @Override
  public Optional<LoginToken> consumeToken(String hash, Instant now) {
    LoginToken token = tokens.remove(hash);
    return token == null || token.expiresAt().isBefore(now) ? Optional.empty()
        : Optional.of(token);
  }

  @Override
  public void saveSession(Session session) {
    sessions.put(session.hash(), session);
  }

  @Override
  public Optional<Session> findSession(String hash, Instant now) {
    Session session = sessions.get(hash);
    return session == null || session.expiresAt().isBefore(now) ? Optional.empty()
        : Optional.of(session);
  }

  @Override
  public void addChat(String hash, String chatId) {
    sessions.computeIfPresent(hash, (k, s) -> {
      Set<String> chats = new HashSet<>(s.chats());
      chats.add(chatId);
      return new Session(s.hash(), s.userId(), s.userName(), Set.copyOf(chats), s.createdAt(),
          s.expiresAt());
    });
  }

  @Override
  public void deleteSession(String hash) {
    sessions.remove(hash);
  }

  @Override
  public long deleteUserSessions(long userId) {
    long before = sessions.size();
    sessions.values().removeIf(s -> s.userId() == userId);
    return before - sessions.size();
  }
}
