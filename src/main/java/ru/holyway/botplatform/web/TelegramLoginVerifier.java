package ru.holyway.botplatform.web;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.StringJoiner;

/**
 * Checks the data Telegram appends to a login button URL (login_url): the fields are signed with
 * HMAC-SHA256 keyed by SHA-256 of the bot token, so only Telegram can produce them.
 * See https://core.telegram.org/widgets/login#checking-authorization
 */
public class TelegramLoginVerifier {

  /** Our own parameters of the login URL; everything else comes from Telegram and is signed. */
  private static final java.util.Set<String> OWN = java.util.Set.of("hash", "chat", "script");

  private static final org.slf4j.Logger LOGGER =
      org.slf4j.LoggerFactory.getLogger(TelegramLoginVerifier.class);

  public record TelegramUser(long id, String firstName, String username) {
  }

  private final byte[] key;
  private final byte[] miniKey;
  private final Duration maxAge;

  public TelegramLoginVerifier(String botToken, Duration maxAge) {
    this.key = botToken == null || botToken.isBlank() ? null : sha256(botToken);
    this.miniKey = key == null ? null
        : hmac("WebAppData".getBytes(StandardCharsets.UTF_8), botToken);
    this.maxAge = maxAge;
  }

  public Optional<TelegramUser> verify(Map<String, String> params, Instant now) {
    String hash = params.get("hash");
    String id = params.get("id");
    String authDate = params.get("auth_date");
    if (key == null || hash == null || id == null || authDate == null
        || !hash.matches("[0-9a-f]{64}") || !id.matches("\\d{1,20}")
        || !authDate.matches("\\d{1,12}")) {
      LOGGER.info("Telegram login rejected: {} (fields {})", hash == null ? "no Telegram data "
          + "(login not confirmed in Telegram)" : "malformed data", new java.util.TreeSet<>(
          params.keySet()));
      return Optional.empty();
    }
    byte[] expected = hmac(key, dataCheckString(params));
    if (!MessageDigest.isEqual(expected, HexFormat.of().parseHex(hash))) {
      LOGGER.info("Telegram login rejected: bad signature (fields {})",
          new java.util.TreeSet<>(params.keySet()));
      return Optional.empty();
    }
    Instant issued = Instant.ofEpochSecond(Long.parseLong(authDate));
    if (issued.isBefore(now.minus(maxAge)) || issued.isAfter(now.plusSeconds(60))) {
      LOGGER.info("Telegram login rejected: auth_date {} s old",
          now.getEpochSecond() - issued.getEpochSecond());
      return Optional.empty();
    }
    return Optional.of(new TelegramUser(Long.parseLong(id), params.get("first_name"),
        params.get("username")));
  }

  /** Every field Telegram appended, sorted by name, "key=value" joined by new lines. */
  static String dataCheckString(Map<String, String> params) {
    StringJoiner data = new StringJoiner("\n");
    new java.util.TreeMap<>(params).forEach((field, value) -> {
      if (!OWN.contains(field) && value != null) {
        data.add(field + "=" + value);
      }
    });
    return data.toString();
  }

  /** Test helper: the hash Telegram would compute. */
  static String sign(String botToken, Map<String, String> fields) {
    TelegramLoginVerifier v = new TelegramLoginVerifier(botToken, Duration.ZERO);
    return HexFormat.of().formatHex(hmac(v.key, dataCheckString(fields)));
  }

  /** Mini App initData has its own key and includes chat and signature in the signed fields. */
  public Optional<TelegramUser> verifyMiniApp(Map<String, String> params, Instant now) {
    String hash = params.getOrDefault("hash", "");
    String date = params.getOrDefault("auth_date", "");
    if (miniKey == null || !hash.matches("[0-9a-f]{64}") || !date.matches("[0-9]{1,12}")) {
      return Optional.empty();
    }
    Instant issued = Instant.ofEpochSecond(Long.parseLong(date));
    if (issued.isBefore(now.minusSeconds(600)) || issued.isAfter(now.plusSeconds(60))) {
      return Optional.empty();
    }
    StringJoiner data = new StringJoiner("\n");
    for (var field : new java.util.TreeMap<>(params).entrySet()) {
      if (field.getKey().equals("hash")) continue;
      String value = field.getValue();
      if (!field.getKey().matches("[a-zA-Z0-9_]+") || value == null
          || value.contains("\n") || value.contains("\r")) return Optional.empty();
      data.add(field.getKey() + "=" + value);
    }
    if (!MessageDigest.isEqual(hmac(miniKey, data.toString()), HexFormat.of().parseHex(hash))) {
      return Optional.empty();
    }
    try {
      var user = new com.fasterxml.jackson.databind.ObjectMapper().readTree(params.get("user"));
      var id = user.path("id");
      if (!id.isIntegralNumber() || !id.canConvertToLong() || id.asLong() <= 0) {
        return Optional.empty();
      }
      return Optional.of(new TelegramUser(id.asLong(), user.path("first_name").asText(null),
          user.path("username").asText(null)));
    } catch (java.io.IOException | IllegalArgumentException e) {
      return Optional.empty();
    }
  }

  private static byte[] hmac(byte[] key, String data) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(key, "HmacSHA256"));
      return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static byte[] sha256(String value) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
