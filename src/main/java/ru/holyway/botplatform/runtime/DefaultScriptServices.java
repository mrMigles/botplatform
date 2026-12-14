package ru.holyway.botplatform.runtime;

import ru.holyway.botplatform.config.BotProperties;
import ru.holyway.botplatform.scripting.ScriptServices;
import ru.holyway.botplatform.scripting.http.ScriptHttpClient;
import ru.holyway.botplatform.stats.StatsCollector;
import ru.holyway.botplatform.storage.ChatKvStore;
import ru.holyway.botplatform.storage.SecretStore;
import ru.holyway.botplatform.storage.StatDelta;
import ru.holyway.botplatform.storage.StatsStore;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public class DefaultScriptServices implements ScriptServices {

  private static final Set<String> ADMIN_STATUSES = Set.of("creator", "administrator");
  private static final Set<String> MEMBER_STATUSES = Set.of("creator", "administrator", "member",
      "restricted");

  private final ChatKvStore kv;
  private final SecretStore secrets;
  private final ScriptHttpClient http;
  private final PermissionService permissions;
  private final StatsCollector stats;
  private final StatsStore statsStore;
  private final BotProperties properties;

  public DefaultScriptServices(ChatKvStore kv, SecretStore secrets, ScriptHttpClient http,
                               PermissionService permissions, StatsCollector stats,
                               StatsStore statsStore, BotProperties properties) {
    this.kv = kv;
    this.secrets = secrets;
    this.http = http;
    this.permissions = permissions;
    this.stats = stats;
    this.statsStore = statsStore;
    this.properties = properties;
  }

  @Override
  public boolean mayReadChatSecrets(String chatId, long ownerId) {
    return ownerId == 0 || chatId.equals(String.valueOf(ownerId))
        || permissions.isChatAdmin(chatId, ownerId);
  }

  @Override
  public ChatKvStore kv() {
    return kv;
  }

  @Override
  public SecretStore secrets() {
    return secrets;
  }

  @Override
  public ScriptHttpClient http() {
    return http;
  }

  @Override
  public void checkChatAccess(String scriptChatId, long ownerId, String targetChatId,
                              boolean admin) {
    if (targetChatId.equals(scriptChatId)) {
      return;
    }
    if (ownerId == 0) {
      throw new SecurityException("Скрипт без владельца не может действовать в других чатах");
    }
    String status = permissions.memberStatus(targetChatId, ownerId);
    Set<String> required = admin ? ADMIN_STATUSES : MEMBER_STATUSES;
    if (!required.contains(status)) {
      throw new SecurityException("Автор скрипта должен быть " + (admin ? "администратором" : "участником")
          + " чата " + targetChatId);
    }
  }

  @Override
  public void checkOwnChatAdmin(String chatId, long ownerId, String source) {
    if (ownerId == 0 || chatId.equals(String.valueOf(ownerId))
        || AdminActions.frozen(chatId, source) || permissions.isChatAdmin(chatId, ownerId)) {
      return;
    }
    throw new SecurityException("Удалять и менять чужие сообщения, закреплять и переименовывать "
        + "чат могут только скрипты администраторов чата. Попросите администратора сохранить "
        + "этот скрипт — он станет его автором.");
  }

  @Override
  public int maxActionsPerExecution() {
    return properties.scripts().maxActionsPerExecution();
  }

  @Override
  public String metrics(String chatId) {
    Instant from = Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.HOURS);
    List<StatDelta> buckets = new ArrayList<>(statsStore.range(from, Instant.now().plusSeconds(3600)));
    buckets.addAll(stats.pendingSnapshot());
    long count = 0;
    long total = 0;
    long max = 0;
    for (StatDelta d : buckets) {
      if (d.chatId().equals(chatId) && !d.scriptId().startsWith("_")) {
        count += d.executions();
        total += d.totalMillis();
        max = Math.max(max, d.maxMillis());
      }
    }
    return "Last hour metrics: \n\n" + chatId + ": count: " + count + ", full: " + total
        + " ms, max: " + max + " ms, avg: " + (count == 0 ? 0 : total / count) + " ms\n";
  }
}
