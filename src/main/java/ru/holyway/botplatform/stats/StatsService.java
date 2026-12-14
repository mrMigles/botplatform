package ru.holyway.botplatform.stats;

import ru.holyway.botplatform.runtime.ScriptRuntime;
import ru.holyway.botplatform.runtime.ScriptRuntime.LoadedScript;
import ru.holyway.botplatform.storage.AiRequest;
import ru.holyway.botplatform.storage.AiRequestStore;
import ru.holyway.botplatform.storage.ChatInfo;
import ru.holyway.botplatform.storage.ChatInfoStore;
import ru.holyway.botplatform.storage.ScriptRecord;
import ru.holyway.botplatform.storage.StatDelta;
import ru.holyway.botplatform.storage.StatsStore;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Aggregates hourly buckets into the numbers and series shown by /stats. */
public class StatsService {

  public enum Period {
    DAY("24 ч", Duration.ofHours(24), Duration.ofHours(1), "HH:mm"),
    WEEK("7 дней", Duration.ofDays(7), Duration.ofHours(6), "dd.MM"),
    MONTH("30 дней", Duration.ofDays(30), Duration.ofDays(1), "dd.MM");

    final String label;
    final Duration length;
    final Duration bucket;
    final String pattern;

    Period(String label, Duration length, Duration bucket, String pattern) {
      this.label = label;
      this.length = length;
      this.bucket = bucket;
      this.pattern = pattern;
    }

    public String label() {
      return label;
    }

    public static Period of(String code) {
      return switch (code) {
        case "7d" -> WEEK;
        case "30d" -> MONTH;
        default -> DAY;
      };
    }

    public String code() {
      return switch (this) {
        case WEEK -> "7d";
        case MONTH -> "30d";
        default -> "24h";
      };
    }
  }

  public record Totals(long messages, long executions, long errors, long totalMillis,
                       long maxMillis, int activeChats) {
    public long avgMillis() {
      return executions == 0 ? 0 : totalMillis / executions;
    }

    public double errorRate() {
      return executions == 0 ? 0 : errors * 100.0 / executions;
    }
  }

  public record Ranked(String id, String name, long value, long errors) {
  }

  public record Series(List<String> labels, List<Long> messages, List<Long> executions,
                       List<Long> errors, List<Long> ai, List<Long> aiErrors,
                       List<Long> tokens) {
  }

  /** LLM spend; cost in micro-USD. Never carries what was asked: prompts stay private. */
  public record TokenUsage(long input, long output, long microUsd) {
    public long total() {
      return input + output;
    }

    public double usd() {
      return microUsd / 1_000_000.0;
    }
  }

  public record ChatSpend(String chatId, String name, long tokens, long microUsd, long requests) {
  }

  public record ScriptSummary(int total, int groovy, int js, int disabled, int broken,
                              int review, int scheduled, int fromAi, int chats) {
  }

  /** Counts only: the request texts are sensitive and never leave the AI request store. */
  public record AiSummary(long requests, long done, long failed, long rejected, long users) {
  }

  private final StatsStore store;
  private final StatsCollector collector;
  private final ScriptRuntime runtime;
  private final ChatInfoStore chats;
  private final AiRequestStore aiRequests;
  private final ZoneId zone;

  public StatsService(StatsStore store, StatsCollector collector, ScriptRuntime runtime,
                      ChatInfoStore chats, AiRequestStore aiRequests, ZoneId zone) {
    this.store = store;
    this.collector = collector;
    this.runtime = runtime;
    this.chats = chats;
    this.aiRequests = aiRequests;
    this.zone = zone;
  }

  public List<StatDelta> buckets(Period period) {
    Instant from = Instant.now().minus(period.length).truncatedTo(ChronoUnit.HOURS);
    List<StatDelta> buckets = new ArrayList<>(store.range(from, Instant.now().plusSeconds(3600)));
    collector.pendingSnapshot().stream().filter(d -> !d.hour().isBefore(from))
        .forEach(buckets::add);
    return buckets;
  }

  public Totals totals(Collection<StatDelta> buckets) {
    long messages = 0;
    long executions = 0;
    long errors = 0;
    long total = 0;
    long max = 0;
    Set<String> active = new HashSet<>();
    for (StatDelta d : buckets) {
      if (StatDelta.MESSAGES.equals(d.scriptId())) {
        messages += d.executions();
        active.add(d.chatId());
      } else if (!d.special()) {
        executions += d.executions();
        errors += d.errors();
        total += d.totalMillis();
        max = Math.max(max, d.maxMillis());
      }
    }
    return new Totals(messages, executions, errors, total, max, active.size());
  }

  public Series series(Period period, Collection<StatDelta> buckets) {
    long bucketSeconds = period.bucket.toSeconds();
    Instant end = Instant.now();
    int count = (int) (period.length.toSeconds() / bucketSeconds);
    long firstBucket = Math.floorDiv(end.getEpochSecond(), bucketSeconds) - count + 1;
    List<String> labels = new ArrayList<>();
    long[] messages = new long[count];
    long[] executions = new long[count];
    long[] errors = new long[count];
    long[] ai = new long[count];
    long[] aiErrors = new long[count];
    long[] tokens = new long[count];
    DateTimeFormatter format = DateTimeFormatter.ofPattern(period.pattern).withZone(zone);
    for (int i = 0; i < count; i++) {
      labels.add(format.format(Instant.ofEpochSecond((firstBucket + i) * bucketSeconds)));
    }
    for (StatDelta d : buckets) {
      int index = (int) (Math.floorDiv(d.hour().getEpochSecond(), bucketSeconds) - firstBucket);
      if (index < 0 || index >= count) {
        continue;
      }
      if (StatDelta.MESSAGES.equals(d.scriptId())) {
        messages[index] += d.executions();
      } else if (StatDelta.AI.equals(d.scriptId())) {
        ai[index] += d.executions();
        aiErrors[index] += d.errors();
      } else if (StatDelta.TOKENS.equals(d.scriptId())) {
        tokens[index] += d.executions() + d.errors();
      } else if (!d.special()) {
        executions[index] += d.executions();
        errors[index] += d.errors();
      }
    }
    return new Series(labels, list(messages), list(executions), list(errors), list(ai),
        list(aiErrors), list(tokens));
  }

  public TokenUsage tokens(Collection<StatDelta> buckets) {
    long in = 0;
    long out = 0;
    long cost = 0;
    for (StatDelta d : buckets) {
      if (StatDelta.TOKENS.equals(d.scriptId())) {
        in += d.executions();
        out += d.errors();
        cost += d.totalMillis();
      }
    }
    return new TokenUsage(in, out, cost);
  }

  /** Chats by LLM cost (then tokens). */
  public List<ChatSpend> spendByChat(Collection<StatDelta> buckets, int limit) {
    Map<String, long[]> byChat = new HashMap<>();
    for (StatDelta d : buckets) {
      if (StatDelta.TOKENS.equals(d.scriptId())) {
        long[] v = byChat.computeIfAbsent(d.chatId(), k -> new long[3]);
        v[0] += d.executions() + d.errors();
        v[1] += d.totalMillis();
      } else if (StatDelta.AI.equals(d.scriptId())) {
        byChat.computeIfAbsent(d.chatId(), k -> new long[3])[2] += d.executions();
      }
    }
    return byChat.entrySet().stream()
        .sorted(Comparator.comparingLong((Map.Entry<String, long[]> e) -> e.getValue()[1])
            .thenComparingLong(e -> e.getValue()[0]).reversed())
        .limit(limit)
        .map(e -> new ChatSpend(e.getKey(), chatName(e.getKey()), e.getValue()[0],
            e.getValue()[1], e.getValue()[2]))
        .toList();
  }

  private static List<Long> list(long[] values) {
    List<Long> result = new ArrayList<>(values.length);
    for (long v : values) {
      result.add(v);
    }
    return result;
  }

  public List<Ranked> topChats(Collection<StatDelta> buckets, int limit) {
    Map<String, long[]> byChat = new HashMap<>();
    for (StatDelta d : buckets) {
      if (d.scriptId().startsWith("_")) {
        if (StatDelta.MESSAGES.equals(d.scriptId())) {
          byChat.computeIfAbsent(d.chatId(), k -> new long[3])[2] += d.executions();
        }
        continue;
      }
      long[] v = byChat.computeIfAbsent(d.chatId(), k -> new long[3]);
      v[0] += d.executions();
      v[1] += d.errors();
    }
    return byChat.entrySet().stream()
        .sorted(Comparator.comparingLong((Map.Entry<String, long[]> e) -> e.getValue()[0])
            .thenComparingLong(e -> e.getValue()[2]).reversed())
        .limit(limit)
        .map(e -> new Ranked(e.getKey(), chatName(e.getKey()), e.getValue()[0], e.getValue()[1]))
        .toList();
  }

  public List<Ranked> topScripts(Collection<StatDelta> buckets, int limit, boolean byErrors) {
    Map<String, long[]> byScript = new HashMap<>();
    for (StatDelta d : buckets) {
      if (d.scriptId().startsWith("_")) {
        continue;
      }
      long[] v = byScript.computeIfAbsent(d.scriptId(), k -> new long[2]);
      v[0] += d.executions();
      v[1] += d.errors();
    }
    Comparator<Map.Entry<String, long[]>> order = byErrors
        ? Comparator.comparingLong(e -> e.getValue()[1])
        : Comparator.comparingLong(e -> e.getValue()[0]);
    return byScript.entrySet().stream()
        .filter(e -> !byErrors || e.getValue()[1] > 0)
        .sorted(order.reversed())
        .limit(limit)
        .map(e -> new Ranked(e.getKey(), scriptName(e.getKey()), e.getValue()[0],
            e.getValue()[1]))
        .toList();
  }

  public ScriptSummary scripts() {
    int total = 0;
    int groovy = 0;
    int js = 0;
    int disabled = 0;
    int broken = 0;
    int review = 0;
    int scheduled = 0;
    int ai = 0;
    Set<String> chatIds = new HashSet<>();
    for (LoadedScript s : runtime.all()) {
      total++;
      chatIds.add(s.record().chatId());
      if (ScriptRecord.ENGINE_JS.equals(s.record().engine())) {
        js++;
      } else {
        groovy++;
      }
      if (s.loadError() != null) {
        broken++;
      } else if (!s.active()) {
        disabled++;
      }
      if (s.legacyUnsafe()) {
        review++;
      }
      if (s.scheduled()) {
        scheduled++;
      }
      if ("ai".equals(s.record().origin())) {
        ai++;
      }
    }
    return new ScriptSummary(total, groovy, js, disabled, broken, review, scheduled, ai,
        chatIds.size());
  }

  public AiSummary ai(Period period) {
    List<AiRequest> all = aiRequests.since(Instant.now().minus(period.length));
    long done = all.stream().filter(r -> AiRequest.DONE.equals(r.status())).count();
    long failed = all.stream().filter(r -> AiRequest.FAILED.equals(r.status())).count();
    long rejected = all.stream().filter(r -> AiRequest.REJECTED.equals(r.status())).count();
    long users = all.stream().map(AiRequest::userId).distinct().count();
    return new AiSummary(all.size(), done, failed, rejected, users);
  }

  public int knownChats() {
    return chats.all().size();
  }

  public List<LoadedScript> needingReview() {
    return runtime.all().stream().filter(s -> s.legacyUnsafe() || s.loadError() != null)
        .toList();
  }

  String chatName(String chatId) {
    return chats.find(chatId).map(ChatInfo::displayName).orElse(chatId);
  }

  String scriptName(String scriptId) {
    return runtime.find(scriptId)
        .map(s -> "#" + scriptId + " " + s.record().title() + " · " + chatName(s.record().chatId()))
        .orElse("#" + scriptId + " (удалён)");
  }
}
