package ru.holyway.botplatform.storage;

import org.junit.jupiter.api.Test;
import ru.holyway.botplatform.storage.memory.MemorySecretStore;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class EncryptingSecretStoreTest {

  @Test
  void roundTripEncryptsInDelegate() {
    MemorySecretStore raw = new MemorySecretStore();
    EncryptingSecretStore store = new EncryptingSecretStore(raw, "pass");
    store.put("1", "token", "super-secret");
    String stored = raw.get("1", "token");
    assertTrue(stored.startsWith("enc:v1:"));
    assertFalse(stored.contains("super-secret"));
    assertEquals("super-secret", store.get("1", "token"));
  }

  @Test
  void sameValueEncryptsDifferentlyEachTime() {
    MemorySecretStore raw = new MemorySecretStore();
    EncryptingSecretStore store = new EncryptingSecretStore(raw, "pass");
    store.put("1", "a", "v");
    store.put("1", "b", "v");
    assertNotEquals(raw.get("1", "a"), raw.get("1", "b"));
  }

  @Test
  void unicodeAndEmptyValues() {
    EncryptingSecretStore store = new EncryptingSecretStore(new MemorySecretStore(), "pass");
    store.put("1", "u", "пароль 🔐");
    store.put("1", "e", "");
    assertEquals("пароль 🔐", store.get("1", "u"));
    assertEquals("", store.get("1", "e"));
  }

  @Test
  void legacyPlaintextStillReadable() {
    MemorySecretStore raw = new MemorySecretStore();
    raw.put("1", "old", "plain");
    assertEquals("plain", new EncryptingSecretStore(raw, "pass").get("1", "old"));
  }

  @Test
  void withoutPassphraseStoredAsIs() {
    MemorySecretStore raw = new MemorySecretStore();
    EncryptingSecretStore store = new EncryptingSecretStore(raw, null);
    store.put("1", "k", "v");
    assertEquals("v", raw.get("1", "k"));
    assertEquals("v", store.get("1", "k"));
    new EncryptingSecretStore(raw, "  ").put("1", "k2", "v2");
    assertEquals("v2", raw.get("1", "k2"));
  }

  @Test
  void encryptedValueWithoutKeyReturnsNull() {
    MemorySecretStore raw = new MemorySecretStore();
    new EncryptingSecretStore(raw, "pass").put("1", "k", "v");
    assertNull(new EncryptingSecretStore(raw, null).get("1", "k"));
  }

  @Test
  void wrongKeyReturnsNull() {
    MemorySecretStore raw = new MemorySecretStore();
    new EncryptingSecretStore(raw, "pass").put("1", "k", "v");
    assertNull(new EncryptingSecretStore(raw, "other").get("1", "k"));
  }

  @Test
  void corruptedCiphertextReturnsNull() {
    MemorySecretStore raw = new MemorySecretStore();
    raw.put("1", "k", "enc:v1:!!!not-base64!!!");
    raw.put("1", "short", "enc:v1:AAAA");
    EncryptingSecretStore store = new EncryptingSecretStore(raw, "pass");
    assertNull(store.get("1", "k"));
    assertNull(store.get("1", "short"));
  }

  @Test
  void listDecrypts() {
    MemorySecretStore raw = new MemorySecretStore();
    EncryptingSecretStore store = new EncryptingSecretStore(raw, "pass");
    raw.put("1", "legacy", "plain");
    store.put("1", "a", "x");
    store.put("1", "b", "y");
    assertEquals(Map.of("legacy", "plain", "a", "x", "b", "y"), store.list("1"));
  }

  @Test
  void putNullRemoves() {
    MemorySecretStore raw = new MemorySecretStore();
    EncryptingSecretStore store = new EncryptingSecretStore(raw, "pass");
    store.put("1", "k", "v");
    store.put("1", "k", null);
    assertNull(store.get("1", "k"));
    assertNull(raw.get("1", "k"));
  }
}
