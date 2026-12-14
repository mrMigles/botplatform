package ru.holyway.botplatform.web;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import ru.holyway.botplatform.config.BotProperties;
import ru.holyway.botplatform.storage.WebAuthStore;
import ru.holyway.botplatform.storage.WebAuthStore.Session;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Set;

/**
 * Login flow of the web editor: a one-time token issued in Telegram (/web) is exchanged for a
 * long lived session cookie. Secrets are 256 bit random values; only their hashes are stored.
 */
public class WebAuthService {

  public static final String COOKIE = "bp_session";
  private static final SecureRandom RANDOM = new SecureRandom();

  private final WebAuthStore store;
  private final BotProperties.Web settings;
  private final Cache<String, Optional<Session>> cache = Caffeine.newBuilder()
      .expireAfterWrite(Duration.ofSeconds(30)).maximumSize(10_000).build();

  public WebAuthService(WebAuthStore store, BotProperties.Web settings) {
    this.store = store;
    this.settings = settings;
  }

  static String secret() {
    byte[] bytes = new byte[32];
    RANDOM.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  static String hash(String secret) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
          .digest(secret.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** @return the raw one-time token to put into the login link */
  public String issueToken(long userId, String userName, String chatId) {
    return issueToken(userId, userName, chatId, "chat=" + chatId);
  }

  /** @param redirect URL fragment to open after login (chat=..&script=..) */
  public String issueToken(long userId, String userName, String chatId, String redirect) {
    String token = secret();
    store.saveToken(hash(token), new WebAuthStore.LoginToken(userId, userName, chatId, redirect,
        Instant.now().plus(settings.loginTokenTtl())));
    return token;
  }

  /** A successful login: session secret for the cookie and where to go next. */
  public record Login(String session, String redirect) {
  }

  public String loginUrl(String token) {
    return settings.baseUrl() + "/auth?t=" + token;
  }

  /**
   * Exchanges a login token. When the browser already has a session of the same user, the chat
   * is added to it instead of creating a new one.
   *
   * @return raw session secret for the cookie, empty when the token is invalid or used
   */
  public Optional<Login> login(String token, String currentSession) {
    if (token == null || token.length() > 100) {
      return Optional.empty();
    }
    Optional<WebAuthStore.LoginToken> consumed = store.consumeToken(hash(token), Instant.now());
    if (consumed.isEmpty()) {
      return Optional.empty();
    }
    WebAuthStore.LoginToken login = consumed.get();
    Optional<Session> existing = resolve(currentSession);
    if (existing.isPresent() && existing.get().userId() == login.userId()) {
      store.addChat(existing.get().hash(), login.chatId());
      cache.invalidate(existing.get().hash());
      return Optional.of(new Login(currentSession, login.redirect()));
    }
    return Optional.of(new Login(createSession(login.userId(), login.userName(),
        Set.of(login.chatId())), login.redirect()));
  }

  /**
   * Login confirmed by Telegram (login button). Reuses the browser's session of the same user.
   *
   * @return raw session secret for the cookie
   */
  public String loginTelegram(long userId, String userName, String chatId, String currentSession) {
    Optional<Session> existing = resolve(currentSession);
    if (existing.isPresent() && existing.get().userId() == userId) {
      if (chatId != null && !existing.get().chats().contains(chatId)) {
        store.addChat(existing.get().hash(), chatId);
        cache.invalidate(existing.get().hash());
      }
      return currentSession;
    }
    return createSession(userId, userName, chatId == null ? Set.of() : Set.of(chatId));
  }

  public String createSession(long userId, String userName, Set<String> chats) {
    String secret = secret();
    Instant now = Instant.now();
    store.saveSession(new Session(hash(secret), userId, userName, chats, now,
        now.plus(settings.sessionTtl())));
    return secret;
  }

  public Optional<Session> resolve(String rawSession) {
    if (rawSession == null || rawSession.isBlank() || rawSession.length() > 100) {
      return Optional.empty();
    }
    String key = hash(rawSession);
    return cache.get(key, k -> store.findSession(k, Instant.now()));
  }

  public void logout(String rawSession) {
    if (rawSession != null) {
      String key = hash(rawSession);
      store.deleteSession(key);
      cache.invalidate(key);
    }
  }

  public long logoutEverywhere(long userId) {
    cache.invalidateAll();
    return store.deleteUserSessions(userId);
  }

  public Duration sessionTtl() {
    return settings.sessionTtl();
  }

  public boolean configured() {
    return settings.configured();
  }
}
