package ru.holyway.botplatform.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Encrypts secret values at rest with AES-256-GCM when a passphrase is configured. Plain values
 * written before encryption was enabled are still readable, so turning encryption on is safe.
 */
public class EncryptingSecretStore implements SecretStore {

  private static final Logger LOGGER = LoggerFactory.getLogger(EncryptingSecretStore.class);
  private static final String PREFIX = "enc:v1:";
  private static final SecureRandom RANDOM = new SecureRandom();

  private final SecretStore delegate;
  private final SecretKeySpec key;

  public EncryptingSecretStore(SecretStore delegate, String passphrase) {
    this.delegate = delegate;
    this.key = passphrase == null || passphrase.isBlank() ? null : deriveKey(passphrase);
  }

  @Override
  public String get(String scope, String k) {
    return decrypt(delegate.get(scope, k));
  }

  @Override
  public void put(String scope, String k, String value) {
    delegate.put(scope, k, value == null ? null : encrypt(value));
  }

  @Override
  public Map<String, String> list(String scope) {
    Map<String, String> result = new LinkedHashMap<>();
    delegate.list(scope).forEach((k, v) -> result.put(k, decrypt(v)));
    return result;
  }

  String encrypt(String value) {
    if (key == null) {
      return value;
    }
    try {
      byte[] iv = new byte[12];
      RANDOM.nextBytes(iv);
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
      byte[] encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
      return PREFIX + Base64.getEncoder().encodeToString(
          ByteBuffer.allocate(iv.length + encrypted.length).put(iv).put(encrypted).array());
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Could not encrypt secret", e);
    }
  }

  String decrypt(String stored) {
    if (stored == null || !stored.startsWith(PREFIX)) {
      return stored;
    }
    if (key == null) {
      LOGGER.error("Secret is encrypted but SECRETS_KEY is not configured");
      return null;
    }
    try {
      byte[] raw = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, raw, 0, 12));
      return new String(cipher.doFinal(raw, 12, raw.length - 12), StandardCharsets.UTF_8);
    } catch (GeneralSecurityException | IllegalArgumentException e) {
      LOGGER.error("Could not decrypt secret (wrong SECRETS_KEY?)");
      return null;
    }
  }

  private static SecretKeySpec deriveKey(String passphrase) {
    try {
      byte[] hash = MessageDigest.getInstance("SHA-256")
          .digest(passphrase.getBytes(StandardCharsets.UTF_8));
      return new SecretKeySpec(hash, "AES");
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
