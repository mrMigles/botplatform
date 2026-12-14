package ru.holyway.botplatform.web;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TelegramLoginVerifierTest {

  static final String TOKEN = "123:test-token";
  final TelegramLoginVerifier verifier = new TelegramLoginVerifier(TOKEN, Duration.ofHours(24));
  final Instant now = Instant.ofEpochSecond(1_800_000_000L);

  Map<String, String> signed(long authDate) {
    Map<String, String> fields = new HashMap<>();
    fields.put("id", "42");
    fields.put("first_name", "Ann");
    fields.put("last_name", "Lee");
    fields.put("username", "ann");
    fields.put("photo_url", "https://t.me/i/userpic/320/x.jpg");
    fields.put("auth_date", String.valueOf(authDate));
    fields.put("hash", TelegramLoginVerifier.sign(TOKEN, fields));
    fields.put("chat", "-100500");
    fields.put("script", "abc");
    return fields;
  }

  @Test
  void acceptsEveryFieldTelegramSignsAndIgnoresOurOwnParams() {
    Map<String, String> fields = signed(now.getEpochSecond() - 60);
    assertEquals(42, verifier.verify(fields, now).orElseThrow().id());
    fields.put("chat", "-999");
    assertTrue(verifier.verify(fields, now).isPresent(), "redirect params are not signed");
  }

  @Test
  void rejectsTamperedOrAddedFieldsAndStaleLogins() {
    Map<String, String> tampered = signed(now.getEpochSecond());
    tampered.put("id", "43");
    assertTrue(verifier.verify(tampered, now).isEmpty());

    Map<String, String> added = signed(now.getEpochSecond());
    added.put("is_admin", "true");
    assertTrue(verifier.verify(added, now).isEmpty());

    Map<String, String> unconfirmed = signed(now.getEpochSecond());
    unconfirmed.remove("hash");
    assertTrue(verifier.verify(unconfirmed, now).isEmpty());

    assertTrue(verifier.verify(signed(now.getEpochSecond() - 23 * 3600), now).isPresent());
    assertTrue(verifier.verify(signed(now.getEpochSecond() - 25 * 3600), now).isEmpty());
    assertTrue(verifier.verify(signed(now.getEpochSecond() + 3600), now).isEmpty());
  }
}
