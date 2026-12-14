package ru.holyway.botplatform.stats;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.holyway.botplatform.storage.StatDelta;
import ru.holyway.botplatform.storage.StatsStore;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAccumulator;
import java.util.concurrent.atomic.LongAdder;

/**
 * Lock-free in-memory counters, flushed to the {@link StatsStore} in batches. Hot paths (every
 * message, every script execution) never touch the database.
 */
public class StatsCollector {

  private static final Logger LOGGER = LoggerFactory.getLogger(StatsCollector.class);

  private record Key(long hour, String chatId, String scriptId) {
  }

  private static final class Counter {
    final LongAdder executions = new LongAdder();
    final LongAdder errors = new LongAdder();
    final LongAdder totalMillis = new LongAdder();
    final LongAccumulator maxMillis = new LongAccumulator(Math::max, 0);
  }

  private final StatsStore store;
  private volatile Map<Key, Counter> pending = new ConcurrentHashMap<>();
  private final Instant startedAt = Instant.now();

  public StatsCollector(StatsStore store) {
    this.store = store;
  }

  public void recordExecution(String chatId, String scriptId, long millis, boolean error) {
    Counter counter = pending.computeIfAbsent(key(chatId, scriptId), k -> new Counter());
    counter.executions.increment();
    if (error) {
      counter.errors.increment();
    }
    counter.totalMillis.add(millis);
    counter.maxMillis.accumulate(millis);
  }

  public void recordMessage(String chatId) {
    pending.computeIfAbsent(key(chatId, StatDelta.MESSAGES), k -> new Counter())
        .executions.increment();
  }

  public void recordAi(String chatId, long millis, boolean error) {
    recordExecution(chatId, StatDelta.AI, millis, error);
  }

  /** LLM usage, see {@link StatDelta#TOKENS}. */
  public void recordTokens(String chatId, ru.holyway.botplatform.ai.LlmClient.Usage usage) {
    if (usage == null || usage.inputTokens() + usage.outputTokens() == 0) {
      return;
    }
    Counter counter = pending.computeIfAbsent(key(chatId, StatDelta.TOKENS), k -> new Counter());
    counter.executions.add(usage.inputTokens());
    counter.errors.add(usage.outputTokens());
    counter.totalMillis.add(Math.round(usage.costUsd() * 1_000_000));
  }

  public Instant startedAt() {
    return startedAt;
  }

  /** Writes accumulated counters; on failure they are merged back and retried next time. */
  public synchronized void flush() {
    Map<Key, Counter> batch = pending;
    pending = new ConcurrentHashMap<>();
    List<StatDelta> deltas = snapshot(batch);
    if (deltas.isEmpty()) {
      return;
    }
    try {
      store.add(deltas);
    } catch (Exception e) {
      LOGGER.warn("Could not flush {} stat buckets: {}", deltas.size(), e.getMessage());
      for (StatDelta d : deltas) {
        Counter counter = pending.computeIfAbsent(
            new Key(d.hour().getEpochSecond(), d.chatId(), d.scriptId()), k -> new Counter());
        counter.executions.add(d.executions());
        counter.errors.add(d.errors());
        counter.totalMillis.add(d.totalMillis());
        counter.maxMillis.accumulate(d.maxMillis());
      }
    }
  }

  /** Not yet flushed buckets, so reports are always up to date. */
  public List<StatDelta> pendingSnapshot() {
    return snapshot(pending);
  }

  private static List<StatDelta> snapshot(Map<Key, Counter> map) {
    List<StatDelta> result = new ArrayList<>(map.size());
    map.forEach((k, c) -> result.add(new StatDelta(Instant.ofEpochSecond(k.hour()), k.chatId(),
        k.scriptId(), c.executions.sum(), c.errors.sum(), c.totalMillis.sum(),
        c.maxMillis.get())));
    return result;
  }

  private static Key key(String chatId, String scriptId) {
    return new Key(Instant.now().truncatedTo(ChronoUnit.HOURS).getEpochSecond(), chatId,
        scriptId == null ? "?" : scriptId);
  }
}
