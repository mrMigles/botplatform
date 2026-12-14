package ru.holyway.botplatform.storage;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;

/**
 * Login tokens and browser sessions of the web editor. Only SHA-256 hashes of the secrets are
 * stored: a database leak does not leak working sessions.
 */
public interface WebAuthStore {

  /** @param redirect URL fragment opened after login, e.g. chat=-100&script=abc */
  record LoginToken(long userId, String userName, String chatId, String redirect,
                    Instant expiresAt) {
  }

  record Session(String hash, long userId, String userName, Set<String> chats,
                 Instant createdAt, Instant expiresAt) {
  }

  void saveToken(String hash, LoginToken token);

  /** Atomically removes and returns the token if it exists and has not expired. */
  Optional<LoginToken> consumeToken(String hash, Instant now);

  void saveSession(Session session);

  Optional<Session> findSession(String hash, Instant now);

  void addChat(String hash, String chatId);

  void deleteSession(String hash);

  long deleteUserSessions(long userId);
}
