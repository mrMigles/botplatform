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
  private final Duration maxAge;

  public TelegramLoginVerifier(String botToken, Duration maxAge) {
    this.key = botToken == null || botToken.isBlank() ? null : sha256(botToken);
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
    byte[] expected = hmac(dataCheckString(params));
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
    return HexFormat.of().formatHex(v.hmac(dataCheckString(fields)));
  }

  private byte[] hmac(String data) {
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
