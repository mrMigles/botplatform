package ru.holyway.botplatform.storage;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

/** Hourly statistic buckets. Writes are increments, so several instances can flush safely. */
public interface StatsStore {

  void add(Collection<StatDelta> deltas);

  /** All buckets with {@code from <= hour < to}. */
  List<StatDelta> range(Instant from, Instant to);
}
