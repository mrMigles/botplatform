package ru.holyway.botplatform.scripting.engine.js;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.EnvironmentAccess;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.PolyglotAccess;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.ResourceLimits;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.SourceSection;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.io.IOAccess;
import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.scheduling.support.PeriodicTrigger;
import ru.holyway.botplatform.config.BotProperties;
import ru.holyway.botplatform.scripting.ScriptLimitException;
import ru.holyway.botplatform.scripting.engine.CompiledScript;
import ru.holyway.botplatform.scripting.engine.ScheduleSpec;
import ru.holyway.botplatform.scripting.engine.ScriptCompileException;
import ru.holyway.botplatform.scripting.engine.ScriptEngine;
import ru.holyway.botplatform.scripting.media.FfmpegMediaConverter;
import ru.holyway.botplatform.scripting.media.MediaConverter;
import ru.holyway.botplatform.storage.ScriptRecord;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v2: JavaScript in a GraalJS sandbox. Every execution gets a fresh context (no state leaks
 * between runs or chats) from a shared engine (parsed code is cached, ~1 ms per context).
 *
 * <p>The sandbox has no host class lookup, no IO, no threads, no processes, no environment and
 * no polyglot access; only {@link JsHost} methods annotated with {@code @Export} are reachable.
 * Executions are bounded by a statement limit, a wall clock timeout, a maximum string length
 * and a heap guard.
 */
public class JsScriptEngine implements ScriptEngine {

  private static final Pattern EVERY = Pattern.compile("^\\s*(\\d+)\\s*([smhd])\\s*$");

  private final Engine engine;
  private final Source bootstrap;
  private final BotProperties.Scripts limits;
  private final ZoneId defaultZone;
  private final String botUsername;
  private final JsMemoryGuard memoryGuard = new JsMemoryGuard();
  private final MediaConverter mediaConverter = FfmpegMediaConverter.fromEnvironment();
  private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(
      r -> {
        Thread t = new Thread(r, "js-watchdog");
        t.setDaemon(true);
        return t;
      });

  public JsScriptEngine(BotProperties properties) {
    this.limits = properties.scripts();
    this.defaultZone = ZoneId.of(properties.timezone());
    this.botUsername = properties.telegram().username();
    this.engine = Engine.newBuilder("js")
        .allowExperimentalOptions(true)
        .option("engine.WarnInterpreterOnly", "false")
        .option("js.string-length-limit", String.valueOf(limits.jsMaxStringLength()))
        .out(OutputStream.nullOutputStream())
        .err(OutputStream.nullOutputStream())
        .build();
    try (InputStream in = getClass().getResourceAsStream("/scripting/v2-bootstrap.js")) {
      this.bootstrap = Source.newBuilder("js", new String(in.readAllBytes(),
          StandardCharsets.UTF_8), "bootstrap.js").cached(true).build();
    } catch (IOException | NullPointerException e) {
      throw new IllegalStateException("Could not load v2 bootstrap", e);
    }
  }

  @Override
  public String id() {
    return ScriptRecord.ENGINE_JS;
  }

  public String botUsername() {
    return botUsername;
  }

  public MediaConverter mediaConverter() {
    return mediaConverter;
  }

  public ZoneId defaultZone() {
    return defaultZone;
  }

  @Override
  public CompiledScript compile(ScriptRecord record, boolean strict)
      throws ScriptCompileException {
    Source source = Source.newBuilder("js", record.source(), "script.js").cached(true)
        .buildLiteral();
    JsHost host = new JsHost(new CompileTimeServices(), call -> {
      throw new IllegalStateException("HTTP недоступен при компиляции");
    }, null, record.chatId(), record.ownerId(), "{}", botUsername, null, null, defaultZone);
    try {
      execute(host, source, api -> null);
    } catch (JsScriptException | ScriptLimitException e) {
      throw new ScriptCompileException(e.getMessage(), e);
    } catch (RuntimeException e) {
      throw new ScriptCompileException(e.getMessage(), e);
    }
    if (host.registrations().isEmpty() && host.schedules().isEmpty()) {
      throw new ScriptCompileException("Скрипт ничего не регистрирует: добавьте on.text(...), "
          + "on.command(...), on.message(...), every(...) или cron(...). Справка: /js");
    }
    List<ScheduleSpec> schedules = new ArrayList<>();
    for (JsHost.Schedule schedule : host.schedules()) {
      schedules.add(schedule(schedule));
    }
    return new JsCompiledScript(this, source, host.registrations(), schedules,
        host.order() == null ? 100 : host.order());
  }

  static ScheduleSpec schedule(JsHost.Schedule schedule) throws ScriptCompileException {
    ZoneId zone;
    try {
      zone = schedule.zone() == null || schedule.zone().isBlank() ? null : ZoneId.of(schedule.zone());
    } catch (Exception e) {
      throw new ScriptCompileException("Неизвестный часовой пояс: " + schedule.zone());
    }
    if ("every".equals(schedule.type())) {
      Matcher m = EVERY.matcher(schedule.spec());
      if (!m.matches()) {
        throw new ScriptCompileException("every: используйте формат '30s', '5m', '2h', '1d': "
            + schedule.spec());
      }
      long amount = Long.parseLong(m.group(1));
      Duration period = switch (m.group(2)) {
        case "s" -> Duration.ofSeconds(amount);
        case "m" -> Duration.ofMinutes(amount);
        case "h" -> Duration.ofHours(amount);
        default -> Duration.ofDays(amount);
      };
      if (period.compareTo(Duration.ofMinutes(1)) < 0) {
        period = Duration.ofMinutes(1); // protect Telegram limits
      }
      PeriodicTrigger trigger = new PeriodicTrigger(period);
      trigger.setInitialDelay(period);
      return new ScheduleSpec(trigger, "every " + schedule.spec());
    }
    String[] parts = schedule.spec().trim().split("\\s+");
    String expression = parts.length == 5 ? "0 " + schedule.spec().trim() : schedule.spec().trim();
    if (!CronExpression.isValidExpression(expression)) {
      throw new ScriptCompileException("Неверное cron выражение: " + schedule.spec());
    }
    Trigger trigger = zone == null ? new CronTrigger(expression) : new CronTrigger(expression, zone);
    return new ScheduleSpec(trigger, "cron " + schedule.spec() + (zone == null ? "" : " " + zone));
  }

  /**
   * Runs bootstrap and script in a fresh sandbox, then {@code body} with the bootstrap API.
   * Translates sandbox failures into readable exceptions.
   */
  <T> T execute(JsHost host, Source source, Function<Value, T> body) {
    Context context = Context.newBuilder("js")
        .engine(engine)
        .allowHostAccess(HostAccess.EXPLICIT)
        .allowHostClassLookup(className -> false)
        .allowIO(IOAccess.NONE)
        .allowCreateThread(false)
        .allowCreateProcess(false)
        .allowNativeAccess(false)
        .allowEnvironmentAccess(EnvironmentAccess.NONE)
        .allowPolyglotAccess(PolyglotAccess.NONE)
        .allowValueSharing(false)
        .allowInnerContextOptions(false)
        .resourceLimits(ResourceLimits.newBuilder()
            .statementLimit(limits.jsStatementLimit(), null).build())
        .out(OutputStream.nullOutputStream())
        .err(OutputStream.nullOutputStream())
        .build();
    memoryGuard.add(context);
    ScheduledFuture<?> timeout = watchdog.schedule(() -> {
      host.stopTyping();
      try {
        context.close(true);
      } catch (Exception ignored) {
        // finished meanwhile
      }
    }, limits.jsTimeout().toMillis(), TimeUnit.MILLISECONDS);
    try {
      Value api = context.eval(bootstrap).execute(host);
      context.eval(source);
      return body.apply(api);
    } catch (PolyglotException e) {
      throw translate(e, source);
    } finally {
      timeout.cancel(false);
      host.stopTyping();
      memoryGuard.remove(context);
      try {
        context.close();
      } catch (Exception ignored) {
        // cancelled context
      }
    }
  }

  RuntimeException translate(PolyglotException e, Source source) {
    if (e.isResourceExhausted()) {
      return new ScriptLimitException("Превышен лимит инструкций (" + limits.jsStatementLimit()
          + ") — бесконечный цикл?");
    }
    if (e.isCancelled()) {
      return new ScriptLimitException("Скрипт выполнялся дольше " + limits.jsTimeout().toSeconds()
          + " с или превысил лимит памяти и был остановлен");
    }
    if (e.isHostException()) {
      Throwable host = e.asHostException();
      if (host instanceof RuntimeException runtime) {
        return runtime;
      }
      return new JsScriptException(host.getMessage(), host);
    }
    String location = "";
    SourceSection section = e.getSourceLocation();
    if (section != null && section.getSource() != null
        && section.getSource().getName().equals(source.getName())) {
      location = " (строка " + section.getStartLine() + ")";
    }
    return new JsScriptException(e.getMessage() + location, e);
  }

  public void close() {
    watchdog.shutdownNow();
    engine.close(true);
  }

  /** Nothing is reachable while registering handlers; phases make sure of it. */
  private static final class CompileTimeServices implements ru.holyway.botplatform.scripting.ScriptServices {
    @Override
    public void checkOwnChatAdmin(String chatId, long ownerId, String source) {
      throw new IllegalStateException("действия недоступны при компиляции");
    }

    @Override
    public ru.holyway.botplatform.storage.ChatKvStore kv() {
      throw new IllegalStateException("store недоступен при компиляции");
    }

    @Override
    public ru.holyway.botplatform.storage.SecretStore secrets() {
      throw new IllegalStateException("secrets недоступны при компиляции");
    }

    @Override
    public ru.holyway.botplatform.scripting.http.ScriptHttpClient http() {
      throw new IllegalStateException("http недоступен при компиляции");
    }

    @Override
    public void checkChatAccess(String scriptChatId, long ownerId, String targetChatId,
                                boolean admin) {
      throw new IllegalStateException("недоступно при компиляции");
    }

    @Override
    public int maxActionsPerExecution() {
      return 0;
    }

    @Override
    public String metrics(String chatId) {
      return "";
    }
  }
}
