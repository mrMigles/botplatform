package ru.holyway.botplatform.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * All runtime configuration of the bot in one place. Every value can be overridden with an
 * environment variable (see application.yml for the mapping).
 */
@ConfigurationProperties("bot")
public record BotProperties(
    @DefaultValue Telegram telegram,
    /* "mongo" (default) or "memory" (no persistence, for local runs and tests). */
    @DefaultValue("mongo") String storage,
    /* Comma separated Telegram user ids allowed to use admin commands (/stats). */
    @DefaultValue("") String admins,
    /* Optional passphrase; when set, secrets (/put) are stored AES-GCM encrypted. */
    @DefaultValue("") String secretsKey,
    /* Time zone used to display dates in the bot UI. */
    @DefaultValue("Europe/Moscow") String timezone,
    @DefaultValue Workers workers,
    @DefaultValue Scripts scripts,
    @DefaultValue Ha ha,
    @DefaultValue Ai ai,
    @DefaultValue Web web) {

  public Set<Long> adminIds() {
    if (admins == null || admins.isBlank()) {
      return Set.of();
    }
    return Arrays.stream(admins.split("[,; ]+"))
        .map(String::trim)
        .filter(s -> !s.isEmpty())
        .map(Long::parseLong)
        .collect(Collectors.toUnmodifiableSet());
  }

  public boolean isMemoryStorage() {
    return "memory".equalsIgnoreCase(storage);
  }

  public record Telegram(@DefaultValue("") String username, @DefaultValue("") String token) {

    public boolean configured() {
      return !username.isBlank() && !token.isBlank();
    }
  }

  /** Update processing: updates are partitioned by chat id, so every chat is handled in order. */
  public record Workers(@DefaultValue("10") int threads, @DefaultValue("100") int queueSize) {
  }

  public record Scripts(
      /* Maximum number of scripts in a single chat. */
      @DefaultValue("100") int maxPerChat,
      /* Maximum source length of a single script. */
      @DefaultValue("20000") int maxSourceLength,
      /* Wall clock limit for a single JS (v2) handler execution (downloads, conversions, uploads included). */
      @DefaultValue("60s") Duration jsTimeout,
      /* Statement limit for a single JS (v2) execution, protects from endless loops. */
      @DefaultValue("2000000") long jsStatementLimit,
      /* Maximum string length inside JS (protects heap from `s += s` bombs). */
      @DefaultValue("5000000") int jsMaxStringLength,
      /* Maximum Telegram actions (send/reply/delete...) a single execution may perform. */
      @DefaultValue("50") int maxActionsPerExecution,
      @DefaultValue Http http) {
  }

  public record Http(
      @DefaultValue("10s") Duration connectTimeout,
      @DefaultValue("30s") Duration readTimeout,
      /* Maximum response body that a script may download. */
      @DefaultValue("5000000") int maxResponseBytes,
      /* Block requests to private/loopback networks (SSRF protection). */
      @DefaultValue("true") boolean denyPrivateNetworks,
      /* Internal services scripts may still call, by exact host name (docker service names). */
      @DefaultValue("instaprovider") java.util.List<String> allowedInternalHosts) {
  }

  /** High availability: several instances, only the leader polls Telegram and runs cron. */
  public record Ha(
      @DefaultValue("true") boolean enabled,
      @DefaultValue("") String instanceId,
      @DefaultValue("30s") Duration leaseTtl,
      @DefaultValue("10s") Duration heartbeat) {
  }

  public record Ai(
      /* OpenAI compatible chat completions endpoint base, e.g. https://api.openai.com/v1 */
      @DefaultValue("") String baseUrl,
      @DefaultValue("") String apiKey,
      @DefaultValue("") String model,
      /* "openai" (chat/completions) or "anthropic" (messages API). */
      @DefaultValue("openai") String provider,
      @DefaultValue("4") int maxIterations,
      /* Ask OpenAI compatible endpoints for a JSON object answer (response_format). */
      @DefaultValue("true") boolean jsonMode,
      @DefaultValue("8000") int maxOutputTokens,
      @DefaultValue("180s") Duration requestTimeout,
      /* Minimal pause between two requests of one user (protects from double taps). */
      @DefaultValue("20s") Duration userCooldown,
      /* Requests per chat per rolling 24 hours. */
      @DefaultValue("150") int chatDailyLimit,
      /* Requests processed at the same time over the whole bot. */
      @DefaultValue("10") int maxConcurrent,
      /* Requests per user per rolling hour. */
      @DefaultValue("10") int userHourlyLimit,
      @DefaultValue Max max) {

    public record Max(@DefaultValue("0") long ownerId, @DefaultValue("") String model,
                      @DefaultValue("32000") int outputTokens,
                      @DefaultValue("600s") Duration timeout) {
    }

    public Ai forMax() {
      return new Ai(baseUrl, apiKey, max.model(), provider, maxIterations, jsonMode,
          max.outputTokens(), max.timeout(), userCooldown, chatDailyLimit, maxConcurrent,
          userHourlyLimit, max);
    }

    public boolean configured() {
      return !baseUrl.isBlank() && !model.isBlank();
    }
  }

  /** Web script editor. */
  public record Web(
      /* Public base URL of this service, e.g. https://bot.example.com; empty disables /web. */
      @DefaultValue("") String publicUrl,
      @DefaultValue("30d") Duration sessionTtl,
      @DefaultValue("10m") Duration loginTokenTtl,
      /* Local development only: GET /dev-login creates a session for user 1 (memory storage). */
      @DefaultValue("false") boolean devLogin,
      /* "Open editor" buttons as Telegram login buttons; needs /setdomain in @BotFather. */
      @DefaultValue("true") boolean telegramLogin) {

    public boolean configured() {
      return !publicUrl.isBlank();
    }

    public String baseUrl() {
      return publicUrl.replaceAll("/+$", "");
    }
  }
}
