package ru.holyway.botplatform.web;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.StringJoiner;

/**
 * Checks the data Telegram appends to a login button URL (login_url): the fields are signed with
 * HMAC-SHA256 keyed by SHA-256 of the bot token, so only Telegram can produce them.
 * See https://core.telegram.org/widgets/login#checking-authorization
 */
public class TelegramLoginVerifier {

  /** Signed fields in the order of the data-check-string (alphabetical). */
  private static final List<String> FIELDS = List.of("auth_date", "first_name", "id",
      "last_name", "photo_url", "username");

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
      return Optional.empty();
    }
    StringJoiner data = new StringJoiner("\n");
    for (String field : FIELDS) {
      String value = params.get(field);
      if (value != null) {
        data.add(field + "=" + value);
      }
    }
    byte[] expected = hmac(data.toString());
    if (!MessageDigest.isEqual(expected, HexFormat.of().parseHex(hash))) {
      return Optional.empty();
    }
    Instant issued = Instant.ofEpochSecond(Long.parseLong(authDate));
    if (issued.isBefore(now.minus(maxAge)) || issued.isAfter(now.plusSeconds(60))) {
      return Optional.empty();
    }
    return Optional.of(new TelegramUser(Long.parseLong(id), params.get("first_name"),
        params.get("username")));
  }

  /** Test helper: the hash Telegram would compute. */
  static String sign(String botToken, Map<String, String> fields) {
    TelegramLoginVerifier v = new TelegramLoginVerifier(botToken, Duration.ZERO);
    StringJoiner data = new StringJoiner("\n");
    for (String field : FIELDS) {
      if (fields.get(field) != null) {
        data.add(field + "=" + fields.get(field));
      }
    }
    return HexFormat.of().formatHex(v.hmac(data.toString()));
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
