package ru.holyway.botplatform.storage;

import org.bson.Document;
import org.junit.jupiter.api.Test;
import ru.holyway.botplatform.storage.memory.MemoryChatKvStore;
import ru.holyway.botplatform.storage.memory.MemoryScriptStore;
import ru.holyway.botplatform.storage.memory.MemorySecretStore;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LegacyDataMigrationTest {

  private final MemoryScriptStore scripts = new MemoryScriptStore();
  private final MemoryChatKvStore kv = new MemoryChatKvStore();
  private final MemorySecretStore secrets = new MemorySecretStore();

  private static Document legacy() {
    return new Document()
        .append("scripts", new Document("-100123", List.of(
            "script().when(any()).then(message.send(\"5\\$\")).owner(42)",
            "script().when(any()).then(message.send(\"second\"))")))
        .append("scriptMap", new Document("-100123", new Document("a\\+b", "v").append("n", 5)))
        .append("secretStorage", new Document("777", new Document("token", "x")));
  }

  @Test
  void migratesEverything() {
    LegacyDataMigration.Result r = LegacyDataMigration.migrate(legacy(), scripts, kv, secrets);
    assertEquals(List.of(2, 2, 1, 0), r.asList());

    List<ScriptRecord> list = scripts.findByChat("-100123");
    assertEquals(2, list.size());
    ScriptRecord first = list.get(0);
    assertEquals("script().when(any()).then(message.send(\"5$\"))", first.source());
    assertEquals(42, first.ownerId());
    assertEquals(0, list.get(1).ownerId());
    assertTrue(list.get(1).source().contains("second"));
    assertEquals(ScriptRecord.ENGINE_GROOVY, first.engine());
    assertEquals("migration", first.origin());
    assertTrue(first.enabled());

    assertEquals("v", kv.get("-100123", "a.b"));
    assertEquals(5, kv.get("-100123", "n"));
    assertEquals("x", secrets.get("777", "token"));
  }

  @Test
  void isIdempotent() {
    LegacyDataMigration.migrate(legacy(), scripts, kv, secrets);
    List<String> ids = scripts.findAll().stream().map(ScriptRecord::id).toList();
    LegacyDataMigration.Result again = LegacyDataMigration.migrate(legacy(), scripts, kv, secrets);
    assertEquals(2, scripts.count());
    assertEquals(ids, scripts.findAll().stream().map(ScriptRecord::id).toList());
    assertEquals(2, again.scripts);
  }

  @Test
  void nonStringAndBlankEntriesFail() {
    Document doc = new Document("scripts", new Document("1", List.of("ok", 5, "  ", "ok2")));
    LegacyDataMigration.Result r = LegacyDataMigration.migrate(doc, scripts, kv, secrets);
    assertEquals(2, r.scripts);
    assertEquals(2, r.failed);
    assertEquals(2, scripts.count());
  }

  @Test
  void emptyDocumentAndNullValues() {
    LegacyDataMigration.Result r =
        LegacyDataMigration.migrate(new Document(), scripts, kv, secrets);
    assertEquals(List.of(0, 0, 0, 0), r.asList());
    Document doc = new Document("scriptMap", new Document("1", new Document("k", null)))
        .append("secretStorage", new Document("1", new Document("k", null)));
    r = LegacyDataMigration.migrate(doc, scripts, kv, secrets);
    assertEquals(List.of(0, 0, 0, 0), r.asList());
  }

  @Test
  void nonListScriptsEntryIsSkipped() {
    Document doc = new Document("scripts", new Document("1", "not a list"));
    assertEquals(0, LegacyDataMigration.migrate(doc, scripts, kv, secrets).scripts);
  }

  @Test
  void secretValuesAreStringified() {
    Document doc = new Document("secretStorage", new Document("1", new Document("n", 12)));
    LegacyDataMigration.migrate(doc, scripts, kv, secrets);
    assertEquals("12", secrets.get("1", "n"));
  }

  @Test
  void legacySourceStripsOwnerAndUnescapesDollar() {
    assertEquals("a$b", LegacyDataMigration.legacySource("a\\$b.owner(5)"));
    assertEquals("plain", LegacyDataMigration.legacySource("plain"));
    assertEquals("x", LegacyDataMigration.legacySource("x.owner()"));
  }

  @Test
  void legacyOwner() {
    assertEquals(42, LegacyDataMigration.legacyOwner("x.owner(42)"));
    assertEquals(0, LegacyDataMigration.legacyOwner("x"));
    assertEquals(0, LegacyDataMigration.legacyOwner("x.owner()"));
    assertEquals(9, LegacyDataMigration.legacyOwner("x.owner(1).owner(9)"));
  }

  @Test
  void unescapeKey() {
    assertEquals("a.b.c", LegacyDataMigration.unescapeKey("a\\+b\\+c"));
    assertEquals("plain", LegacyDataMigration.unescapeKey("plain"));
  }

  @Test
  void legacyIdIsDeterministicAndSensitive() {
    String id = LegacyDataMigration.legacyId("1", 0, "s");
    assertEquals(id, LegacyDataMigration.legacyId("1", 0, "s"));
    assertEquals(13, id.length());
    assertTrue(id.startsWith("L"));
    assertNotEquals(id, LegacyDataMigration.legacyId("1", 1, "s"));
    assertNotEquals(id, LegacyDataMigration.legacyId("2", 0, "s"));
    assertNotEquals(id, LegacyDataMigration.legacyId("1", 0, "t"));
  }
}
