package ru.holyway.botplatform.web;

import ru.holyway.botplatform.telegram.TelegramBot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestParam;
import ru.holyway.botplatform.scripting.ScriptCatalog;
import ru.holyway.botplatform.storage.CatalogStore.Entry;
import ru.holyway.botplatform.ai.AiAgentService;
import ru.holyway.botplatform.ai.ScriptTestHarness;
import ru.holyway.botplatform.command.ScriptDescriber;
import ru.holyway.botplatform.command.ScriptViews;
import ru.holyway.botplatform.config.BotProperties;
import ru.holyway.botplatform.runtime.IsolatedScriptServices;
import ru.holyway.botplatform.runtime.ScriptRuntime;
import ru.holyway.botplatform.runtime.ScriptRuntime.LoadedScript;
import ru.holyway.botplatform.scripting.ExamplesCatalog;
import ru.holyway.botplatform.scripting.engine.HandleResult;
import ru.holyway.botplatform.scripting.engine.ScheduleSpec;
import ru.holyway.botplatform.scripting.engine.ScriptCompileException;
import ru.holyway.botplatform.scripting.engine.ScriptEvent;
import ru.holyway.botplatform.scripting.engine.groovy.GroovyDslEngine;
import ru.holyway.botplatform.scripting.engine.js.JsCompiledScript;
import ru.holyway.botplatform.scripting.engine.js.JsHost;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngine;
import ru.holyway.botplatform.scripting.engine.js.RecordingChatGateway;
import ru.holyway.botplatform.scripting.http.ScriptHttpClient;
import ru.holyway.botplatform.storage.ErrorLogStore;
import ru.holyway.botplatform.storage.ScriptRecord;
import ru.holyway.botplatform.storage.SecretStore;
import ru.holyway.botplatform.telegram.TelegramMessageEntity;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** JSON API of the web script editor. Every endpoint requires a session (see filter). */
@RestController
@RequestMapping("/api")
public class ApiController {

  private static final Pattern LINE = Pattern.compile(
      "(?:строка (\\d+))|(?:script\\.js:(\\d+))|(?:@ line (\\d+))|(?:line (\\d+))");
  private static final ObjectMapper JSON = new ObjectMapper();

  static final class ApiException extends RuntimeException {
    final HttpStatus status;

    ApiException(HttpStatus status, String message) {
      super(message);
      this.status = status;
    }
  }

  public record ScriptDto(String id, String chatId, String engine, String name, String feature,
                          String title, String source, boolean enabled, String status,
                          String loadError, boolean legacyUnsafe, long ownerId, String origin,
                          Instant createdAt, Instant updatedAt, List<String> triggers,
                          long executions, long errors, long avgMillis, boolean canManage) {
  }

  public record ScriptRequest(String engine, String source, String name, String feature,
                              String catalogId) {
  }

  public record ValidateRequest(String chatId, String engine, String source) {
  }

  public record PlaygroundRequest(String source, JsonNode event, boolean reset) {
  }

  private final ScriptRuntime runtime;
  private final WebAccess access;
  private final ScriptViews views;
  private final ErrorLogStore errors;
  private final ExamplesCatalog examples;
  private final ScriptCatalog catalog;
  private final GroovyDslEngine groovy;
  private final JsScriptEngine js;
  private final SecretStore secrets;
  private final ScriptHttpClient http;
  private final BotProperties properties;
  private final org.springframework.beans.factory.ObjectProvider<AiAgentService> ai;
  private final org.springframework.beans.factory.ObjectProvider<TelegramBot> telegram;
  private final WebChangeNotifier notifier;
  private final Cache<String, IsolatedScriptServices> playgrounds = Caffeine.newBuilder()
      .expireAfterAccess(Duration.ofMinutes(30)).maximumSize(2_000).build();

  public ApiController(ScriptRuntime runtime, WebAccess access, ScriptViews views,
                       ErrorLogStore errors, ExamplesCatalog examples, ScriptCatalog catalog,
                       GroovyDslEngine groovy,
                       JsScriptEngine js, SecretStore secrets, ScriptHttpClient http,
                       BotProperties properties,
                       org.springframework.beans.factory.ObjectProvider<AiAgentService> ai,
                       org.springframework.beans.factory.ObjectProvider<TelegramBot> telegram) {
    this.ai = ai;
    this.telegram = telegram;
    this.runtime = runtime;
    this.access = access;
    this.views = views;
    this.errors = errors;
    this.examples = examples;
    this.catalog = catalog;
    this.groovy = groovy;
    this.js = js;
    this.secrets = secrets;
    this.http = http;
    this.properties = properties;
    this.notifier = new WebChangeNotifier(properties.telegram().configured()
        ? telegram::getIfAvailable : null, views);
  }

  // ------------------------------------------------------------------ reading

  @GetMapping("/me")
  public Map<String, Object> me(@RequestAttribute(WebUser.ATTRIBUTE) WebUser user) {
    Map<String, Object> result = new LinkedHashMap<>();
    result.put("id", user.id());
    result.put("name", user.name());
    result.put("botAdmin", access.isBotAdmin(user));
    result.put("chats", access.chats(user));
    result.put("expiresAt", user.session().expiresAt());
    AiAgentService agent = ai.getIfAvailable();
    result.put("aiEnabled", agent != null && agent.enabled());
    result.put("aiModel", agent == null ? null : agent.model());
    return result;
  }

  @GetMapping("/chats/{chatId}/scripts")
  public List<ScriptDto> scripts(@RequestAttribute(WebUser.ATTRIBUTE) WebUser user,
                                 @PathVariable String chatId) {
    requireView(user, chatId);
    Map<String, ScriptViews.Usage> usage = views.usage24h(chatId);
    return runtime.list(chatId).stream().filter(s -> access.canSee(user, s))
        .map(s -> dto(s, usage, user)).toList();
  }

  @GetMapping("/scripts/{id}")
  public ScriptDto script(@RequestAttribute(WebUser.ATTRIBUTE) WebUser user,
                          @PathVariable String id) {
    LoadedScript script = find(id);
    requireView(user, script.record().chatId());
    if (!access.canSee(user, script)) {
      throw new ApiException(HttpStatus.FORBIDDEN,
          "Чужие скрипты видят только администраторы чата");
    }
    return dto(script, views.usage24h(script.record().chatId()), user);
  }

  @GetMapping("/chats/{chatId}/errors")
  public List<Map<String, Object>> errors(@RequestAttribute(WebUser.ATTRIBUTE) WebUser user,
                                          @PathVariable String chatId) {
    requireView(user, chatId);
    boolean chatAdmin = access.isChatAdmin(user, chatId);
    java.util.Set<String> own = runtime.list(chatId).stream()
        .filter(s -> s.record().ownerId() == user.id()).map(s -> s.record().id())
        .collect(java.util.stream.Collectors.toSet());
    return errors.recent(chatId, 50).stream()
        .filter(e -> chatAdmin || own.contains(e.scriptId())).map(e -> {
      Map<String, Object> item = new LinkedHashMap<>();
      item.put("scriptId", e.scriptId());
      item.put("title", e.scriptTitle());
      item.put("message", e.message());
      item.put("at", e.at());
      return item;
    }).toList();
  }

  public record Publication(String scriptId, boolean personal, String title, String description,
                            String expectedSource) { }

  public record Template(String id, boolean personal, String title, String description,
                         String engine, String source) {
    static Template from(Entry e) {
      return new Template(e.id(), e.personal(), e.title(), e.description(), e.engine(), e.source());
    }
  }

  @GetMapping("/catalog")
  public List<ScriptCatalog.Item> catalog(@RequestAttribute(WebUser.ATTRIBUTE) WebUser user,
                                         @RequestParam(defaultValue = "") String q) {
    return catalog.search(user.id(), q);
  }

  private Entry entry(WebUser user, String id) {
    return catalog.find(user.id(), id).orElseThrow(() ->
        new ApiException(HttpStatus.NOT_FOUND, "Скрипт не найден в каталоге"));
  }

  @GetMapping("/catalog/{id}")
  public Template template(@RequestAttribute(WebUser.ATTRIBUTE) WebUser user,
                           @PathVariable String id) {
    return Template.from(entry(user, id));
  }

  private void requirePublisher(WebUser user) {
    if (!access.isBotAdmin(user)) {
      throw new ApiException(HttpStatus.FORBIDDEN, "Общий каталог меняет администратор бота");
    }
  }

  @PostMapping("/catalog")
  public Template publish(@RequestAttribute(WebUser.ATTRIBUTE) WebUser user,
                          @RequestBody Publication body) {
    if (!body.personal()) requirePublisher(user);
    if (blank(body.scriptId()) == null) throw new IllegalArgumentException("Выберите скрипт");
    LoadedScript script = find(body.scriptId());
    ScriptRecord r = script.record();
    requireView(user, r.chatId());
    requireManage(user, script);
    if (body.personal() && !access.isChatAdmin(user, r.chatId())) {
      throw new ApiException(HttpStatus.FORBIDDEN, "Сохранить может администратор чата");
    }
    if (body.expectedSource() != null && !body.expectedSource().equals(r.source())) {
      throw new ApiException(HttpStatus.CONFLICT, "Код изменился. Обновите страницу и проверьте его");
    }
    checkTemplate(user, r.engine(), r.source());
    var summary = ScriptDescriber.describe(script);
    String title = blank(body.title()) == null ? summary.title() : body.title().strip();
    String description = blank(body.description());
    if (description == null && r.origin() != null && r.origin().startsWith("catalog:")) {
      description = catalog.find(user.id(), r.origin().split(":", 3)[1])
          .filter(e -> e.source().strip().equals(r.source().strip()))
          .map(Entry::description).orElse(null);
    }
    if (description == null) {
      AiAgentService agent = ai.getIfAvailable();
      if (agent != null) description = agent.catalogDescription(r.chatId(), user.id(), r.source());
    }
    if (description == null) {
      description = summary.triggers().isEmpty() ? title : summary.triggersLine();
    }
    return Template.from(catalog.save(null, user.id(), body.personal(), limited(title, 80),
        limited(description, 400), r.engine(), r.source()));
  }

  private static String limited(String value, int max) {
    if (blank(value) == null) throw new IllegalArgumentException("Заполните название и описание");
    return value.strip().substring(0, Math.min(value.strip().length(), max));
  }

  private void checkTemplate(WebUser user, String engine, String source) {
    Map<String, Object> result = validate(user, new ValidateRequest(null, engine, source));
    if (!Boolean.TRUE.equals(result.get("ok"))) {
      throw new IllegalArgumentException(String.valueOf(result.get("error")));
    }
  }

  @PutMapping("/catalog/{id}")
  public Template revise(@RequestAttribute(WebUser.ATTRIBUTE) WebUser user,
                         @PathVariable String id, @RequestBody Template body) {
    requirePublisher(user);
    Entry old = entry(user, id);
    if (old.personal()) throw new IllegalArgumentException("Личную копию можно только удалить");
    checkTemplate(user, old.engine(), body.source());
    return Template.from(catalog.save(old, user.id(), false, limited(body.title(), 80),
        limited(body.description(), 400), old.engine(), body.source()));
  }

  @DeleteMapping("/catalog/{id}")
  public ResponseEntity<Void> removeTemplate(@RequestAttribute(WebUser.ATTRIBUTE) WebUser user,
                                             @PathVariable String id) {
    Entry old = entry(user, id);
    if (!old.personal()) requirePublisher(user);
    catalog.delete(old);
    return ResponseEntity.noContent().build();
  }

  @GetMapping("/examples")
  public List<ExamplesCatalog.Example> examples() {
    return examples.all();
  }

  @GetMapping("/docs")
  public Map<String, String> docs() throws IOException {
    try (InputStream in = getClass().getResourceAsStream("/scripting/docs-v2.md")) {
      return Map.of("js", new String(in.readAllBytes(), StandardCharsets.UTF_8));
    }
  }

  // ------------------------------------------------------------------ changes

  @PostMapping("/chats/{chatId}/scripts")
  public ScriptDto create(@RequestAttribute(WebUser.ATTRIBUTE) WebUser user,
                          @PathVariable String chatId, @RequestBody ScriptRequest body)
      throws Exception {
    requireView(user, chatId);
    String engine = engine(body.engine());
    LoadedScript created = runtime.create(chatId, engine, body.source(), user.id(),
        blank(body.feature()), blank(body.name()),
        body.catalogId() == null ? "web" : entry(user, body.catalogId()).originFor(user.id()));
    notifier.notify(user, created, WebChangeNotifier.Change.CREATED);
    return dto(created, Map.of(), user);
  }

  @PutMapping("/scripts/{id}")
  public ScriptDto update(@RequestAttribute(WebUser.ATTRIBUTE) WebUser user,
                          @PathVariable String id, @RequestBody ScriptRequest body)
      throws Exception {
    LoadedScript script = find(id);
    requireManage(user, script);
    LoadedScript updated = script;
    boolean codeChanged = false;
    boolean metaChanged = false;
    if (body.source() != null && !body.source().strip().equals(script.record().source())) {
      updated = runtime.replace(id, body.source(), user.id());
      codeChanged = true;
    }
    if (!eq(blank(body.name()), script.record().name())
        || !eq(blank(body.feature()), script.record().feature())) {
      updated = runtime.updateMeta(id, body.name(), body.feature()).orElse(updated);
      metaChanged = true;
    }
    if (codeChanged || metaChanged) {
      notifier.notify(user, updated, codeChanged ? WebChangeNotifier.Change.EDITED
          : WebChangeNotifier.Change.RENAMED);
    }
    return dto(updated, views.usage24h(script.record().chatId()), user);
  }

  @PostMapping("/scripts/{id}/enabled")
  public ScriptDto enable(@RequestAttribute(WebUser.ATTRIBUTE) WebUser user,
                          @PathVariable String id, @RequestBody Map<String, Boolean> body) {
    LoadedScript script = find(id);
    requireManage(user, script);
    boolean enabled = Boolean.TRUE.equals(body.get("enabled"));
    LoadedScript updated = runtime.setEnabled(id, enabled).orElse(script);
    if (enabled != script.record().enabled()) {
      notifier.notify(user, updated, enabled ? WebChangeNotifier.Change.ENABLED
          : WebChangeNotifier.Change.DISABLED);
    }
    return dto(updated, views.usage24h(script.record().chatId()), user);
  }

  @DeleteMapping("/scripts/{id}")
  public ResponseEntity<Void> delete(@RequestAttribute(WebUser.ATTRIBUTE) WebUser user,
                                     @PathVariable String id) {
    LoadedScript script = find(id);
    requireManage(user, script);
    if (views.archive(script, user.id()).isEmpty()) {
      throw new ApiException(HttpStatus.CONFLICT, "Скрипт изменился. Обновите страницу.");
    }
    notifier.notify(user, script, WebChangeNotifier.Change.DELETED);
    return ResponseEntity.noContent().build();
  }

  // ------------------------------------------------------------------ editor support

  /** Compiles without saving: live diagnostics in the editor. */
  @PostMapping("/validate")
  public Map<String, Object> validate(@RequestAttribute(WebUser.ATTRIBUTE) WebUser user,
                                      @RequestBody ValidateRequest body) {
    String chatId = body.chatId() == null ? String.valueOf(user.id()) : body.chatId();
    requireView(user, chatId);
    Map<String, Object> result = new LinkedHashMap<>();
    String source = body.source() == null ? "" : body.source();
    if (source.length() > properties.scripts().maxSourceLength()) {
      return error(result, "Скрипт длиннее " + properties.scripts().maxSourceLength()
          + " символов");
    }
    try {
      if (ScriptRecord.ENGINE_GROOVY.equals(engine(body.engine()))) {
        groovy.compileScript(source, user.id(), true);
        result.put("triggers", List.of("script()"));
      } else {
        JsCompiledScript compiled = compileJs(chatId, user.id(), source);
        List<String> triggers = new ArrayList<>();
        compiled.registrations().forEach(r -> triggers.add(r.kind()
            + (r.detail().isBlank() ? "" : " " + r.detail())));
        compiled.schedules().forEach(s -> triggers.add(s.description()));
        result.put("triggers", triggers);
      }
      result.put("ok", true);
      return result;
    } catch (ScriptCompileException e) {
      return error(result, e.getMessage());
    }
  }

  /**
   * Runs a v2 script against a fake chat without saving it: real HTTP, a private store that
   * survives between runs of the same session, recorded Telegram actions.
   */
  @PostMapping("/chats/{chatId}/playground")
  public Map<String, Object> playground(@RequestAttribute(WebUser.ATTRIBUTE) WebUser user,
                                        @PathVariable String chatId,
                                        @RequestBody PlaygroundRequest body) {
    requireView(user, chatId);
    Map<String, Object> result = new LinkedHashMap<>();
    String key = user.session().hash() + "|" + chatId + "|" + access.isChatAdmin(user, chatId);
    if (body.reset()) {
      playgrounds.invalidate(key);
    }
    // chat secrets are readable in the test chat only by chat administrators
    boolean chatAdmin = access.isChatAdmin(user, chatId);
    IsolatedScriptServices services = playgrounds.get(key, k -> new IsolatedScriptServices(
        chatAdmin ? secrets : null, properties.scripts().maxActionsPerExecution(), http));
    JsCompiledScript compiled;
    try {
      compiled = compileJs(chatId, user.id(), body.source() == null ? "" : body.source());
    } catch (ScriptCompileException e) {
      return error(result, e.getMessage());
    }
    ScriptRecord record = new ScriptRecord("playground", chatId, ScriptRecord.ENGINE_JS,
        body.source(), user.id(), null, null, true, "web", Instant.now(), Instant.now());
    RecordingChatGateway gateway = new RecordingChatGateway();
    JsHost.HttpExecutor executor = http::execute;
    JsonNode event = body.event() == null ? JSON.createObjectNode() : body.event();
    String type = event.path("type").asText("message");
    long start = System.nanoTime();
    try {
      List<String> logs;
      boolean handled;
      if (type.equals("schedule")) {
        int index = event.path("index").asInt(0);
        if (index >= compiled.schedules().size()) {
          return error(result, "В скрипте нет расписания №" + (index + 1));
        }
        ScriptEvent scheduleEvent = ScriptTestHarness.event(chatId, event, "message");
        logs = compiled.runSchedule(index, new ScriptEvent(ScriptEvent.Kind.SCHEDULE, chatId,
            scheduleEvent.entity()), services, record, gateway, executor);
        handled = true;
      } else {
        ScriptEvent scriptEvent = ScriptTestHarness.event(chatId, event, type);
        if (!compiled.mayHandle(scriptEvent)) {
          logs = List.of();
          handled = false;
        } else {
          JsCompiledScript.Run run = compiled.run(scriptEvent, services, record, gateway,
              executor);
          logs = run.logs();
          handled = run.result() != HandleResult.SKIPPED;
        }
      }
      result.put("ok", true);
      result.put("handled", handled);
      result.put("logs", logs);
    } catch (RuntimeException e) {
      result.put("ok", false);
      result.put("error", e.getMessage());
    }
    result.put("millis", (System.nanoTime() - start) / 1_000_000);
    result.put("actions", gateway.actions().stream().map(a -> {
      Map<String, Object> action = new LinkedHashMap<>();
      action.put("type", a.type());
      action.put("text", a.text());
      action.put("messageId", a.messageId());
      if (a.options() != null) {
        action.put("html", "HTML".equals(a.options().parseMode()));
        action.put("replyTo", a.options().replyTo());
        action.put("buttons", a.options().buttons());
      }
      return action;
    }).toList());
    result.put("store", services.kv().list(chatId, 50));
    return result;
  }

  // ------------------------------------------------------------------ helpers

  private JsCompiledScript compileJs(String chatId, long userId, String source)
      throws ScriptCompileException {
    ScriptRecord record = new ScriptRecord("validate", chatId, ScriptRecord.ENGINE_JS, source,
        userId, null, null, true, "web", Instant.now(), Instant.now());
    return (JsCompiledScript) js.compile(record, true);
  }

  private static Map<String, Object> error(Map<String, Object> result, String message) {
    result.put("ok", false);
    result.put("error", message);
    Matcher m = LINE.matcher(message == null ? "" : message);
    if (m.find()) {
      for (int i = 1; i <= m.groupCount(); i++) {
        if (m.group(i) != null) {
          result.put("line", Integer.parseInt(m.group(i)));
          break;
        }
      }
    }
    return result;
  }

  private ScriptDto dto(LoadedScript s, Map<String, ScriptViews.Usage> usage, WebUser user) {
    ScriptRecord r = s.record();
    ScriptViews.Usage u = usage.get(r.id());
    ScriptDescriber.Description description = ScriptDescriber.describe(s);
    List<String> triggers = description.triggers();
    String status = s.loadError() != null ? "broken" : !s.active() ? "disabled"
        : s.scheduled() ? "scheduled" : "active";
    return new ScriptDto(r.id(), r.chatId(), r.engine(), r.name(), r.feature(), description.title(),
        r.source(), r.enabled(), status, s.loadError(), s.legacyUnsafe(), r.ownerId(),
        r.origin(), r.createdAt(), r.updatedAt(), triggers,
        u == null ? 0 : u.executions(), u == null ? 0 : u.errors(),
        u == null || u.executions() == 0 ? 0 : u.totalMillis() / u.executions(),
        access.canManage(user, s));
  }

  private LoadedScript find(String id) {
    return runtime.find(id).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND,
        "Скрипт не найден"));
  }

  private void requireView(WebUser user, String chatId) {
    if (!WebAccess.canonicalChatId(chatId)) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "Неверный id чата");
    }
    if (!access.canView(user, chatId)) {
      throw new ApiException(HttpStatus.FORBIDDEN, "Нет доступа к этому чату");
    }
  }

  private void requireManage(WebUser user, LoadedScript script) {
    if (!access.canManage(user, script)) {
      throw new ApiException(HttpStatus.FORBIDDEN,
          "Менять скрипт может автор или администратор чата");
    }
  }

  private static String engine(String engine) {
    return ScriptRecord.ENGINE_GROOVY.equals(engine) ? ScriptRecord.ENGINE_GROOVY
        : ScriptRecord.ENGINE_JS;
  }

  private static String blank(String value) {
    return value == null || value.isBlank() ? null : value.strip();
  }

  private static boolean eq(String a, String b) {
    return a == null ? b == null : a.equals(b);
  }

  @ExceptionHandler(ApiException.class)
  public ResponseEntity<Map<String, String>> api(ApiException e) {
    return ResponseEntity.status(e.status).body(Map.of("error", e.getMessage()));
  }

  @ExceptionHandler({ScriptCompileException.class, ScriptRuntime.LimitExceededException.class,
      IllegalArgumentException.class})
  public ResponseEntity<Map<String, Object>> invalid(Exception e) {
    return ResponseEntity.badRequest().body(error(new LinkedHashMap<>(), e.getMessage()));
  }
}
