package ru.holyway.botplatform.storage.memory;

import ru.holyway.botplatform.storage.StatDelta;
import ru.holyway.botplatform.storage.StatsStore;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class MemoryStatsStore implements StatsStore {

  private final Map<String, StatDelta> buckets = new ConcurrentHashMap<>();

  @Override
  public void add(Collection<StatDelta> deltas) {
    for (StatDelta d : deltas) {
      String key = d.hour().getEpochSecond() + "|" + d.chatId() + "|" + d.scriptId();
      buckets.merge(key, d, (a, b) -> new StatDelta(a.hour(), a.chatId(), a.scriptId(),
          a.executions() + b.executions(), a.errors() + b.errors(),
          a.totalMillis() + b.totalMillis(), Math.max(a.maxMillis(), b.maxMillis())));
    }
  }

  @Override
  public List<StatDelta> range(Instant from, Instant to) {
    return buckets.values().stream()
        .filter(d -> !d.hour().isBefore(from) && d.hour().isBefore(to)).toList();
  }
}
