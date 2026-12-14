package ru.holyway.botplatform.web;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.holyway.botplatform.BotLifecycle;
import ru.holyway.botplatform.ai.AiAgentService;
import ru.holyway.botplatform.runtime.ScriptRuntime;
import ru.holyway.botplatform.runtime.ScriptRuntime.LoadedScript;
import ru.holyway.botplatform.stats.StatsCollector;
import ru.holyway.botplatform.stats.StatsService;
import ru.holyway.botplatform.storage.AiRequest;
import ru.holyway.botplatform.storage.AiRequestStore;
import ru.holyway.botplatform.storage.ChatInfo;
import ru.holyway.botplatform.storage.ChatInfoStore;
import ru.holyway.botplatform.storage.StatDelta;

import java.lang.management.ManagementFactory;
import java.lang.management.OperatingSystemMXBean;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Bot-wide numbers for bot admins: load, scripts, AI usage and cost, system resources. Only
 * aggregates: no script code, no user names or ids. Chats the admin is not a member of are shown
 * under an anonymous label.
 */
@RestController
@RequestMapping("/api/admin")
public class AdminStatsController {

  /** Per process: anonymous labels can not be reversed or matched across restarts. */
  private static final byte[] SALT = new SecureRandom().generateSeed(16);

  private final WebAccess access;
  private final ObjectProvider<StatsService> stats;
  private final ObjectProvider<StatsCollector> collector;
  private final ScriptRuntime runtime;
  private final ChatInfoStore chats;
  private final AiRequestStore aiRequests;
  private final ObjectProvider<AiAgentService> ai;
  private final ObjectProvider<BotLifecycle> lifecycle;

  public AdminStatsController(WebAccess access, ObjectProvider<StatsService> stats,
                              ObjectProvider<StatsCollector> collector, ScriptRuntime runtime,
                              ChatInfoStore chats, AiRequestStore aiRequests,
                              ObjectProvider<AiAgentService> ai,
                              ObjectProvider<BotLifecycle> lifecycle) {
    this.access = access;
    this.stats = stats;
    this.collector = collector;
    this.runtime = runtime;
    this.chats = chats;
    this.aiRequests = aiRequests;
    this.ai = ai;
    this.lifecycle = lifecycle;
  }

  @GetMapping("/stats")
  public ResponseEntity<Map<String, Object>> stats(
      @RequestAttribute(WebUser.ATTRIBUTE) WebUser user,
      @RequestParam(defaultValue = "24h") String period) {
    if (!access.isBotAdmin(user)) {
      return ResponseEntity.status(HttpStatus.FORBIDDEN)
          .body(Map.of("error", "Статистика доступна только админам бота"));
    }
    StatsService service = stats.getIfAvailable();
    if (service == null) {
      return ResponseEntity.status(HttpStatus.NOT_FOUND)
          .body(Map.of("error", "Статистика выключена"));
    }
    StatsService.Period p = StatsService.Period.of(period);
    List<StatDelta> buckets = service.buckets(p);
    Map<String, Object> result = new LinkedHashMap<>();
    result.put("period", p.code());
    result.put("periodLabel", p.label());
    result.put("generatedAt", Instant.now());
    result.put("system", system());
    result.put("scripts", service.scripts());
    result.put("knownChats", service.knownChats());

    StatsService.Totals totals = service.totals(buckets);
    Map<String, Object> load = new LinkedHashMap<>();
    load.put("messages", totals.messages());
    load.put("executions", totals.executions());
    load.put("errors", totals.errors());
    load.put("errorRate", Math.round(totals.errorRate() * 10) / 10.0);
    load.put("avgMillis", totals.avgMillis());
    load.put("maxMillis", totals.maxMillis());
    load.put("scriptSeconds", totals.totalMillis() / 1000.0);
    load.put("activeChats", totals.activeChats());
    result.put("load", load);

    result.put("ai", aiSummary(p, buckets));
    StatsService.Series series = service.series(p, buckets);
    Map<String, Object> chart = new LinkedHashMap<>();
    chart.put("labels", series.labels());
    chart.put("messages", series.messages());
    chart.put("executions", series.executions());
    chart.put("errors", series.errors());
    chart.put("ai", series.ai());
    chart.put("tokens", tokenSeries(p, buckets, series.labels().size()));
    result.put("series", chart);
    result.put("chats", chats(user, p, buckets));
    return ResponseEntity.ok(result);
  }

  private Map<String, Object> system() {
    Map<String, Object> system = new LinkedHashMap<>();
    BotLifecycle bot = lifecycle.getIfAvailable();
    StatsCollector c = collector.getIfAvailable();
    Instant started = c != null ? c.startedAt()
        : Instant.ofEpochMilli(ManagementFactory.getRuntimeMXBean().getStartTime());
    system.put("startedAt", started);
    system.put("uptimeSeconds", Duration.between(started, Instant.now()).toSeconds());
    system.put("role", bot == null ? "unknown" : bot.isLeader() ? "leader" : "standby");
    OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
    system.put("cores", os.getAvailableProcessors());
    system.put("systemLoad", round(os.getSystemLoadAverage()));
    if (os instanceof com.sun.management.OperatingSystemMXBean sun) {
      system.put("processCpuSeconds", sun.getProcessCpuTime() / 1_000_000_000L);
      system.put("processCpuPercent", round(sun.getProcessCpuLoad() * 100));
      system.put("hostCpuPercent", round(sun.getCpuLoad() * 100));
    }
    Runtime rt = Runtime.getRuntime();
    system.put("heapUsedMb", (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024));
    system.put("heapMaxMb", rt.maxMemory() / (1024 * 1024));
    system.put("threads", ManagementFactory.getThreadMXBean().getThreadCount());
    system.put("java", Runtime.version().toString());
    return system;
  }

  private Map<String, Object> aiSummary(StatsService.Period p, List<StatDelta> buckets) {
    Map<String, Object> result = new LinkedHashMap<>();
    AiAgentService agent = ai.getIfAvailable();
    result.put("enabled", agent != null && agent.enabled());
    result.put("model", agent == null ? null : agent.model());
    List<AiRequest> requests = aiRequests.since(Instant.now().minus(length(p)));
    Map<String, Long> byStatus = new HashMap<>();
    Set<Long> users = new HashSet<>();
    for (AiRequest r : requests) {
      byStatus.merge(r.status(), 1L, Long::sum);
      if (!AiRequest.REJECTED.equals(r.status())) {
        users.add(r.userId());
      }
    }
    result.put("requests", requests.size());
    result.put("done", byStatus.getOrDefault(AiRequest.DONE, 0L));
    result.put("failed", byStatus.getOrDefault(AiRequest.FAILED, 0L));
    result.put("rejected", byStatus.getOrDefault(AiRequest.REJECTED, 0L));
    result.put("running", byStatus.getOrDefault(AiRequest.RUNNING, 0L));
    result.put("users", users.size());
    long in = 0;
    long out = 0;
    long cost = 0;
    long runs = 0;
    long runMillis = 0;
    for (StatDelta d : buckets) {
      if (StatDelta.TOKENS.equals(d.scriptId())) {
        in += d.executions();
        out += d.errors();
        cost += d.totalMillis();
      } else if (StatDelta.AI.equals(d.scriptId())) {
        runs += d.executions();
        runMillis += d.totalMillis();
      }
    }
    result.put("inputTokens", in);
    result.put("outputTokens", out);
    result.put("costUsd", cost / 1_000_000.0);
    result.put("avgSeconds", runs == 0 ? 0 : Math.round(runMillis / 100.0 / runs) / 10.0);
    return result;
  }

  private static List<Long> tokenSeries(StatsService.Period p, List<StatDelta> buckets, int count) {
    long bucketSeconds = bucketSeconds(p);
    long first = Math.floorDiv(Instant.now().getEpochSecond(), bucketSeconds) - count + 1;
    long[] values = new long[count];
    for (StatDelta d : buckets) {
      int index = (int) (Math.floorDiv(d.hour().getEpochSecond(), bucketSeconds) - first);
      if (StatDelta.TOKENS.equals(d.scriptId()) && index >= 0 && index < count) {
        values[index] += d.executions() + d.errors();
      }
    }
    List<Long> result = new ArrayList<>(count);
    for (long v : values) {
      result.add(v);
    }
    return result;
  }

  private List<Map<String, Object>> chats(WebUser user, StatsService.Period p,
                                          List<StatDelta> buckets) {
    Map<String, long[]> byChat = new HashMap<>();
    // 0 messages, 1 executions, 2 errors, 3 script millis, 4 ai runs, 5 tokens, 6 cost micro-USD
    for (StatDelta d : buckets) {
      long[] v = byChat.computeIfAbsent(d.chatId(), k -> new long[7]);
      if (StatDelta.MESSAGES.equals(d.scriptId())) {
        v[0] += d.executions();
      } else if (StatDelta.AI.equals(d.scriptId())) {
        v[4] += d.executions();
      } else if (StatDelta.TOKENS.equals(d.scriptId())) {
        v[5] += d.executions() + d.errors();
        v[6] += d.totalMillis();
      } else if (!d.special()) {
        v[1] += d.executions();
        v[2] += d.errors();
        v[3] += d.totalMillis();
      }
    }
    Map<String, int[]> scripts = new HashMap<>();
    for (LoadedScript s : runtime.all()) {
      int[] v = scripts.computeIfAbsent(s.record().chatId(), k -> new int[2]);
      v[0]++;
      if (s.loadError() != null) {
        v[1]++;
      }
      byChat.computeIfAbsent(s.record().chatId(), k -> new long[7]);
    }
    List<Map<String, Object>> result = new ArrayList<>();
    byChat.entrySet().stream()
        .sorted(Comparator.comparingLong((Map.Entry<String, long[]> e) -> e.getValue()[3])
            .thenComparingLong(e -> e.getValue()[1])
            .thenComparingLong(e -> e.getValue()[0]).reversed())
        .limit(50)
        .forEach(e -> {
          long[] v = e.getValue();
          int[] s = scripts.getOrDefault(e.getKey(), new int[2]);
          Map<String, Object> row = new LinkedHashMap<>();
          row.put("label", label(user, e.getKey()));
          row.put("group", e.getKey().startsWith("-"));
          row.put("scripts", s[0]);
          row.put("broken", s[1]);
          row.put("messages", v[0]);
          row.put("executions", v[1]);
          row.put("errors", v[2]);
          row.put("scriptSeconds", v[3] / 1000.0);
          row.put("aiRuns", v[4]);
          row.put("tokens", v[5]);
          row.put("costUsd", v[6] / 1_000_000.0);
          result.add(row);
        });
    return result;
  }

  /** The real title only for chats the admin can open in the editor anyway. */
  private String label(WebUser user, String chatId) {
    if (chatId.equals(String.valueOf(user.id()))) {
      return "Личный чат";
    }
    boolean group = chatId.startsWith("-");
    if (group && access.canView(user, chatId)) {
      return chats.find(chatId).map(ChatInfo::displayName).filter(t -> !t.isBlank())
          .orElse("Группа");
    }
    return (group ? "Группа #" : "Личный чат #") + anonymous(chatId);
  }

  private static String anonymous(String chatId) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      digest.update(SALT);
      byte[] hash = digest.digest(chatId.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(hash, 0, 3);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static Duration length(StatsService.Period p) {
    return switch (p) {
      case WEEK -> Duration.ofDays(7);
      case MONTH -> Duration.ofDays(30);
      default -> Duration.ofHours(24);
    };
  }

  private static long bucketSeconds(StatsService.Period p) {
    return switch (p) {
      case WEEK -> 6 * 3600;
      case MONTH -> 86400;
      default -> 3600;
    };
  }

  private static double round(double value) {
    return value < 0 ? -1 : Math.round(value * 10) / 10.0;
  }
}
