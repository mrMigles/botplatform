package ru.holyway.botplatform.stats;

import org.junit.jupiter.api.Test;
import ru.holyway.botplatform.storage.StatDelta;
import ru.holyway.botplatform.storage.StatsStore;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StatsCollectorTest {

  static class FakeStore implements StatsStore {
    final List<StatDelta> added = new ArrayList<>();
    boolean fail;
    int calls;

    @Override
    public void add(Collection<StatDelta> deltas) {
      calls++;
      if (fail) {
        throw new RuntimeException("db down");
      }
      added.addAll(deltas);
    }

    @Override
    public List<StatDelta> range(Instant from, Instant to) {
      return List.of();
    }
  }

  private static StatDelta find(List<StatDelta> list, String chat, String script) {
    return list.stream().filter(d -> d.chatId().equals(chat) && d.scriptId().equals(script))
        .findFirst().orElseThrow();
  }

  @Test
  void aggregatesIntoPending() {
    StatsCollector c = new StatsCollector(new FakeStore());
    c.recordExecution("c", "s", 100, false);
    c.recordExecution("c", "s", 300, true);
    c.recordExecution("c", "s", 50, false);
    c.recordMessage("c");
    c.recordMessage("c");
    c.recordAi("c", 20, true);
    List<StatDelta> p = c.pendingSnapshot();
    StatDelta s = find(p, "c", "s");
    assertEquals(3, s.executions());
    assertEquals(1, s.errors());
    assertEquals(450, s.totalMillis());
    assertEquals(300, s.maxMillis());
    assertEquals(2, find(p, "c", StatDelta.MESSAGES).executions());
    StatDelta ai = find(p, "c", StatDelta.AI);
    assertEquals(1, ai.executions());
    assertEquals(1, ai.errors());
  }

  @Test
  void nullScriptIdBecomesPlaceholder() {
    StatsCollector c = new StatsCollector(new FakeStore());
    c.recordExecution("c", null, 1, false);
    assertEquals("?", c.pendingSnapshot().get(0).scriptId());
  }

  @Test
  void flushMovesDataAndClearsPending() {
    FakeStore store = new FakeStore();
    StatsCollector c = new StatsCollector(store);
    c.recordExecution("c", "s", 10, false);
    c.flush();
    assertEquals(1, store.added.size());
    assertEquals(1, store.added.get(0).executions());
    assertTrue(c.pendingSnapshot().isEmpty());
    c.flush();
    assertEquals(1, store.calls);
  }

  @Test
  void failedFlushKeepsDataAndRetries() {
    FakeStore store = new FakeStore();
    StatsCollector c = new StatsCollector(store);
    c.recordExecution("c", "s", 10, true);
    store.fail = true;
    c.flush();
    StatDelta kept = find(c.pendingSnapshot(), "c", "s");
    assertEquals(1, kept.executions());
    assertEquals(1, kept.errors());
    assertEquals(10, kept.totalMillis());
    c.recordExecution("c", "s", 40, false);
    store.fail = false;
    c.flush();
    assertEquals(1, store.added.size());
    StatDelta d = store.added.get(0);
    assertEquals(2, d.executions());
    assertEquals(50, d.totalMillis());
    assertEquals(40, d.maxMillis());
    assertTrue(c.pendingSnapshot().isEmpty());
  }
}
