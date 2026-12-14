package ru.holyway.botplatform.storage.memory;

import org.junit.jupiter.api.Test;
import ru.holyway.botplatform.storage.AiRequest;
import ru.holyway.botplatform.storage.ScriptError;
import ru.holyway.botplatform.storage.ScriptRecord;
import ru.holyway.botplatform.storage.StatDelta;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MemoryStoresTest {

  private static ScriptRecord script(String chat, String source) {
    return new ScriptRecord(null, chat, ScriptRecord.ENGINE_GROOVY, source, 1, null, null, true,
        "chat", null, null);
  }

  // ---- script store
  @Test
  void scriptInsertGeneratesIdAndKeepsOrder() {
    MemoryScriptStore store = new MemoryScriptStore();
    ScriptRecord a = store.insert(script("c1", "a"));
    ScriptRecord b = store.insert(script("c2", "b"));
    ScriptRecord c = store.insert(script("c1", "c"));
    assertNotNull(a.id());
    assertEquals(3, store.count());
    assertEquals(List.of("a", "b", "c"),
        store.findAll().stream().map(ScriptRecord::source).toList());
    assertEquals(List.of(a.id(), c.id()),
        store.findByChat("c1").stream().map(ScriptRecord::id).toList());
    assertEquals(b.id(), store.findById(b.id()).orElseThrow().id());
    assertTrue(store.findById("nope").isEmpty());
  }

  @Test
  void scriptInsertKeepsGivenId() {
    MemoryScriptStore store = new MemoryScriptStore();
    assertEquals("fixed", store.insert(script("c", "x").withId("fixed")).id());
  }

  @Test
  void scriptUpdateDeleteAndDeleteByChat() {
    MemoryScriptStore store = new MemoryScriptStore();
    ScriptRecord a = store.insert(script("c1", "a"));
    ScriptRecord b = store.insert(script("c1", "b"));
    store.insert(script("c2", "c"));
    store.update(a.withSource("a2", Instant.now()));
    assertEquals("a2", store.findById(a.id()).orElseThrow().source());
    store.update(script("c9", "z").withId("ghost"));
    assertTrue(store.findById("ghost").isEmpty());
    assertEquals("a2", store.findByChat("c1").get(0).source());
    assertTrue(store.delete(b.id()));
    assertFalse(store.delete(b.id()));
    assertEquals(1, store.deleteByChat("c1"));
    assertEquals(0, store.deleteByChat("c1"));
    assertEquals(1, store.count());
  }

  // ---- kv store
  @Test
  void kvPutGetRemove() {
    MemoryChatKvStore kv = new MemoryChatKvStore();
    assertNull(kv.get("c", "k"));
    kv.put("c", "k", "v");
    assertEquals("v", kv.get("c", "k"));
    kv.put("c", "k", null);
    assertNull(kv.get("c", "k"));
    assertFalse(kv.remove("c", "k"));
    kv.put("c", "k", 1);
    assertTrue(kv.remove("c", "k"));
    assertFalse(kv.remove("other", "k"));
  }

  @Test
  void kvIncrement() {
    MemoryChatKvStore kv = new MemoryChatKvStore();
    assertEquals(5, kv.increment("c", "missing", 5));
    assertEquals(7, kv.increment("c", "missing", 2));
    kv.put("c", "n", 10);
    assertEquals(8, kv.increment("c", "n", -2));
    kv.put("c", "s", "41");
    assertEquals(42, kv.increment("c", "s", 1));
    kv.put("c", "bad", "abc");
    assertEquals(3, kv.increment("c", "bad", 3));
  }

  @Test
  void kvListOrderedByKeyWithLimit() {
    MemoryChatKvStore kv = new MemoryChatKvStore();
    kv.put("c", "b", 2);
    kv.put("c", "c", 3);
    kv.put("c", "a", 1);
    assertEquals(List.of("a", "b", "c"), List.copyOf(kv.list("c", 10).keySet()));
    assertEquals(List.of("a", "b"), List.copyOf(kv.list("c", 2).keySet()));
    assertTrue(kv.list("unknown", 5).isEmpty());
  }

  // ---- secret store
  @Test
  void secrets() {
    MemorySecretStore s = new MemorySecretStore();
    assertNull(s.get("1", "k"));
    s.put("1", "b", "2");
    s.put("1", "a", "1");
    assertEquals("1", s.get("1", "a"));
    assertEquals(List.of("a", "b"), List.copyOf(s.list("1").keySet()));
    s.put("1", "a", null);
    assertNull(s.get("1", "a"));
    s.put("nothing", "x", null);
    assertTrue(s.list("nothing").isEmpty());
  }

  // ---- error log
  @Test
  void errorLog() {
    MemoryErrorLogStore log = new MemoryErrorLogStore();
    Instant now = Instant.parse("2024-01-01T10:00:00Z");
    log.append(new ScriptError("c1", "s1", "t", "first", now.minusSeconds(100)));
    log.append(new ScriptError("c2", "s2", "t", "other", now.minusSeconds(50)));
    log.append(new ScriptError("c1", "s1", "t", "second", now.minusSeconds(10)));
    log.append(new ScriptError("c1", null, "t", "third", now));
    assertEquals(List.of("third", "second", "first"),
        log.recent("c1", 10).stream().map(ScriptError::message).toList());
    assertEquals(2, log.recent("c1", 2).size());
    assertEquals(List.of("second", "first"),
        log.recentForScript("s1", 10).stream().map(ScriptError::message).toList());
    assertEquals(1, log.recentForScript("s1", 1).size());
    assertEquals(2, log.countSince(now.minusSeconds(20)));
    assertEquals(4, log.countSince(Instant.EPOCH));
  }

  @Test
  void errorLogIsBounded() {
    MemoryErrorLogStore log = new MemoryErrorLogStore();
    for (int i = 0; i < 2100; i++) {
      log.append(new ScriptError("c", "s", "t", "m" + i, Instant.now()));
    }
    List<ScriptError> all = log.recent("c", 5000);
    assertEquals(2000, all.size());
    assertEquals("m2099", all.get(0).message());
  }

  // ---- stats
  @Test
  void statsMergeSameBucketAndFilterRange() {
    MemoryStatsStore stats = new MemoryStatsStore();
    Instant h1 = Instant.parse("2024-01-01T10:00:00Z");
    Instant h2 = h1.plus(Duration.ofHours(1));
    stats.add(List.of(new StatDelta(h1, "c", "s", 2, 1, 100, 60)));
    stats.add(List.of(new StatDelta(h1, "c", "s", 3, 0, 50, 90),
        new StatDelta(h2, "c", "s", 1, 0, 5, 5)));
    List<StatDelta> all = stats.range(h1, h2.plusSeconds(1));
    assertEquals(2, all.size());
    StatDelta merged = all.stream().filter(d -> d.hour().equals(h1)).findFirst().orElseThrow();
    assertEquals(5, merged.executions());
    assertEquals(1, merged.errors());
    assertEquals(150, merged.totalMillis());
    assertEquals(90, merged.maxMillis());
    assertEquals(1, stats.range(h1, h2).size());
    assertEquals(1, stats.range(h2, h2.plusSeconds(10)).size());
    assertTrue(stats.range(h2.plusSeconds(1), h2.plusSeconds(100)).isEmpty());
  }

  @Test
  void statsDifferentScriptsAreSeparateBuckets() {
    MemoryStatsStore stats = new MemoryStatsStore();
    Instant h = Instant.parse("2024-01-01T10:00:00Z");
    stats.add(List.of(new StatDelta(h, "c", "s1", 1, 0, 1, 1),
        new StatDelta(h, "c", "s2", 1, 0, 1, 1), new StatDelta(h, "d", "s1", 1, 0, 1, 1)));
    assertEquals(3, stats.range(h, h.plusSeconds(1)).size());
  }

  // ---- ai requests
  @Test
  void aiRequestCountsExcludeRejected() {
    MemoryAiRequestStore store = new MemoryAiRequestStore();
    Instant now = Instant.parse("2024-01-01T10:00:00Z");
    AiRequest done = store.insert(ai("c1", 7, AiRequest.DONE, now));
    store.insert(ai("c1", 7, AiRequest.REJECTED, now));
    store.insert(ai("c1", 8, AiRequest.FAILED, now));
    store.insert(ai("c2", 7, AiRequest.RUNNING, now.minusSeconds(1000)));
    assertNotNull(done.id());
    assertEquals(1, store.countByUserSince(7, now.minusSeconds(10)));
    assertEquals(2, store.countByUserSince(7, now.minusSeconds(10000)));
    assertEquals(2, store.countByChatSince("c1", now.minusSeconds(10)));
    assertEquals(4, store.since(now.minusSeconds(10000)).size());
    store.update(done.finish(AiRequest.REJECTED, null, null, 0, now));
    assertEquals(0, store.countByUserSince(7, now.minusSeconds(10)));
  }

  private static AiRequest ai(String chat, long user, String status, Instant at) {
    return new AiRequest(null, chat, user, "p", status, null, null, 0, at, null);
  }

  // ---- lease
  @Test
  void leaseFirstCandidateWinsUntilReleased() {
    MemoryLeaseStore lease = new MemoryLeaseStore();
    Duration ttl = Duration.ofSeconds(30);
    assertTrue(lease.tryAcquire("l", "a", ttl));
    assertTrue(lease.tryAcquire("l", "a", ttl));
    assertFalse(lease.tryAcquire("l", "b", ttl));
    lease.release("l", "b");
    assertFalse(lease.tryAcquire("l", "b", ttl));
    lease.release("l", "a");
    assertTrue(lease.tryAcquire("l", "b", ttl));
  }
}
