package ru.holyway.botplatform.runtime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.TaskScheduler;
import org.telegram.telegrambots.meta.bots.AbsSender;
import ru.holyway.botplatform.config.BotProperties;
import ru.holyway.botplatform.scripting.ScriptServices;
import ru.holyway.botplatform.scripting.engine.CompiledScript;
import ru.holyway.botplatform.scripting.engine.HandleResult;
import ru.holyway.botplatform.scripting.engine.ScheduleSpec;
import ru.holyway.botplatform.scripting.engine.ScriptCompileException;
import ru.holyway.botplatform.scripting.engine.ScriptEngine;
import ru.holyway.botplatform.scripting.engine.ScriptEvent;
import ru.holyway.botplatform.scripting.entity.StaticMessage;
import ru.holyway.botplatform.stats.StatsCollector;
import ru.holyway.botplatform.storage.ErrorLogStore;
import ru.holyway.botplatform.storage.ScriptError;
import ru.holyway.botplatform.storage.ScriptRecord;
import ru.holyway.botplatform.storage.ScriptStore;
import ru.holyway.botplatform.storage.ScriptStore.Deleted;
import ru.holyway.botplatform.storage.ScriptStore.Revision;
import ru.holyway.botplatform.storage.ScriptStore.Share;
import ru.holyway.botplatform.telegram.TelegramMessageEntity;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Registry and executor of all scripts of all chats.
 *
 * <p>Per chat the scripts are kept in an immutable, ordered list that is replaced atomically on
 * every change, so the worker threads read without locks and never see a half updated state
 * (the legacy {@code LinkedMultiValueMap} was mutated while being iterated).
 */
public class ScriptRuntime {

  private static final Logger LOGGER = LoggerFactory.getLogger(ScriptRuntime.class);

  /** A script together with its compiled form (or the reason it could not be compiled). */
  public static final class LoadedScript {
    private final ScriptRecord record;
    private final CompiledScript compiled;
    private final String loadError;
    private final long sequence;
    private volatile List<ScheduledFuture<?>> futures = List.of();

    LoadedScript(ScriptRecord record, CompiledScript compiled, String loadError, long sequence) {
      this.record = record;
      this.compiled = compiled;
      this.loadError = loadError;
      this.sequence = sequence;
    }

    public ScriptRecord record() {
      return record;
    }

    public CompiledScript compiled() {
      return compiled;
    }

    /** Non null when the stored script could not be compiled at all. */
    public String loadError() {
      return loadError;
    }

    public boolean active() {
      return compiled != null && record.enabled() && compiled.enabledInSource();
    }

    public boolean legacyUnsafe() {
      return compiled != null && compiled.legacyUnsafe();
    }

    public boolean scheduled() {
      return compiled != null && !compiled.schedules().isEmpty();
    }

    int order() {
      return compiled == null ? Integer.MAX_VALUE : compiled.order();
    }
  }

  public static final class LimitExceededException extends Exception {
    public LimitExceededException(String message) {
      super(message);
    }
  }

  private static final Comparator<LoadedScript> ORDER =
      Comparator.comparingInt(LoadedScript::order).thenComparingLong(s -> s.sequence);

  private final Map<String, ScriptEngine> engines;
  private final ScriptStore store;
  private final ScriptServices services;
  private final StatsCollector stats;
  private final ErrorLogStore errors;
  private final TaskScheduler scheduler;
  private final BotProperties properties;
  private final PermissionService permissions;

  private final Map<String, List<LoadedScript>> chats = new ConcurrentHashMap<>();
  private final Map<String, LoadedScript> byId = new ConcurrentHashMap<>();
  private long sequence;
  private volatile AbsSender schedulingSender;

  public ScriptRuntime(Collection<ScriptEngine> engines, ScriptStore store,
                       ScriptServices services, StatsCollector stats, ErrorLogStore errors,
                       TaskScheduler scheduler, BotProperties properties,
                       PermissionService permissions) {
    this.engines = engines.stream().collect(Collectors.toMap(ScriptEngine::id,
        Function.identity()));
    this.store = store;
    this.services = services;
    this.stats = stats;
    this.errors = errors;
    this.scheduler = scheduler;
    this.properties = properties;
    this.permissions = permissions;
  }

  // ---------------------------------------------------------------- loading

  /** Compiles every stored script. Scripts that fail stay visible in /list with the error. */
  public synchronized void loadAll() {
    List<ScriptRecord> records = store.findAll();
    int unsafe = 0;
    int broken = 0;
    for (ScriptRecord record : records) {
      LoadedScript loaded = load(record);
      if (loaded.loadError != null) {
        broken++;
      } else if (loaded.legacyUnsafe()) {
        unsafe++;
      }
      put(loaded);
    }
    LOGGER.info("Loaded {} scripts in {} chats ({} need review, {} broken)", records.size(),
        chats.size(), unsafe, broken);
  }

  private LoadedScript load(ScriptRecord record) {
    ScriptEngine engine = engines.get(record.engine());
    if (engine == null) {
      return new LoadedScript(record, null, "Неизвестный движок: " + record.engine(), next());
    }
    try {
      return new LoadedScript(record, engine.compile(record, true), null, next());
    } catch (ScriptCompileException strictError) {
      try {
        // accepted by the old validator: keep it running, but flag it for a review
        CompiledScript compiled = engine.compile(record, false);
        LOGGER.warn("Script {} in chat {} only passes the legacy validator: {}", record.id(),
            record.chatId(), strictError.getMessage());
        return new LoadedScript(record, compiled, null, next());
      } catch (ScriptCompileException e) {
        LOGGER.warn("Script {} in chat {} can not be compiled: {}", record.id(),
            record.chatId(), e.getMessage());
        return new LoadedScript(record, null, e.getMessage(), next());
      }
    }
  }

  private synchronized long next() {
    return ++sequence;
  }

  // ---------------------------------------------------------------- queries

  public List<LoadedScript> list(String chatId) {
    return chats.getOrDefault(chatId, List.of());
  }

  public Optional<LoadedScript> find(String id) {
    return Optional.ofNullable(byId.get(id));
  }

  public Optional<LoadedScript> findBySource(String chatId, String source) {
    String normalized = normalize(source);
    return list(chatId).stream()
        .filter(s -> normalize(s.record.source()).equals(normalized)).findFirst();
  }

  public Collection<LoadedScript> all() {
    return byId.values();
  }

  public boolean hasScripts(String chatId) {
    return !list(chatId).isEmpty();
  }

  // ---------------------------------------------------------------- changes

  /** Validates, compiles (strictly), persists and activates a new script. */
  public synchronized LoadedScript create(String chatId, String engineId, String source, long ownerId,
                             String feature, String name, String origin)
      throws ScriptCompileException, LimitExceededException {
    validate(chatId, source, null, ownerId);
    ScriptEngine engine = engine(engineId);
    Instant now = now();
    ScriptRecord record = new ScriptRecord(null, chatId, engineId, source.strip(), ownerId,
        feature, name, true, origin, now, now);
    CompiledScript compiled = engine.compile(record, true);
    ScriptRecord stored = store.insert(record);
    LoadedScript loaded = new LoadedScript(stored, compiled, null, next());
    put(loaded);
    schedule(loaded);
    return loaded;
  }

  /** Replaces the source of an existing script (edit). */
  public synchronized LoadedScript replace(String id, String newSource)
      throws ScriptCompileException, LimitExceededException {
    return replace(id, newSource, 0);
  }

  /**
   * Edit by a known user. When somebody other than the author rewrites the code, the script
   * becomes theirs: code written by one person must never run with the personal secrets of
   * another (secrets are looked up in the owner's private scope).
   */
  public synchronized LoadedScript replace(String id, String newSource, long editorId)
      throws ScriptCompileException, LimitExceededException {
    LoadedScript current = byId.get(id);
    if (current == null) {
      throw new IllegalArgumentException("Скрипт не найден");
    }
    validate(current.record.chatId(), newSource, id, editorId);
    ScriptRecord record = current.record.withSource(newSource.strip(), now());
    if (editorId != 0 && record.ownerId() != editorId) {
      // whoever rewrites a script becomes its author (also for legacy scripts without one), so
      // the new code never runs with someone else's rights
      record = record.withOwner(editorId);
    }
    CompiledScript compiled = engine(record.engine()).compile(record, true);
    store.update(record);
    LoadedScript loaded = new LoadedScript(record, compiled, null, current.sequence);
    unschedule(current);
    put(loaded);
    schedule(loaded);
    return loaded;
  }

  /** Renames a script or moves it to another feature group (web editor). */
  public synchronized Optional<LoadedScript> updateMeta(String id, String name, String feature) {
    LoadedScript current = byId.get(id);
    if (current == null) {
      return Optional.empty();
    }
    ScriptRecord record = current.record.withMeta(blankToNull(name), blankToNull(feature),
        now());
    store.update(record);
    LoadedScript loaded = new LoadedScript(record, current.compiled, current.loadError,
        current.sequence);
    put(loaded);
    return Optional.of(loaded);
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value.strip();
  }

  /**
   * Reconciles memory with the store: picks up scripts created, changed or deleted by other
   * instances (HA: a standby must be up to date when it takes over, and the web editor may be
   * served by any instance).
   */
  public synchronized void sync() {
    Map<String, ScriptRecord> stored = new java.util.HashMap<>();
    store.findAll().forEach(r -> stored.put(r.id(), r));
    for (LoadedScript current : new ArrayList<>(byId.values())) {
      if (!stored.containsKey(current.record.id())) {
        remove(current);
      }
    }
    for (ScriptRecord record : stored.values()) {
      LoadedScript current = byId.get(record.id());
      if (current != null && same(current.record, record)) {
        continue;
      }
      LoadedScript loaded = load(record);
      if (current != null) {
        loaded = new LoadedScript(loaded.record, loaded.compiled, loaded.loadError,
            current.sequence);
        unschedule(current);
      }
      put(loaded);
      schedule(loaded);
    }
  }

  static boolean same(ScriptRecord a, ScriptRecord b) {
    return a.source().equals(b.source()) && a.enabled() == b.enabled()
        && a.engine().equals(b.engine()) && Objects.equals(a.name(), b.name())
        && Objects.equals(a.feature(), b.feature()) && a.ownerId() == b.ownerId();
  }

  private static Instant now() {
    return Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
  }

  public synchronized Optional<LoadedScript> setEnabled(String id, boolean enabled) {
    LoadedScript current = byId.get(id);
    if (current == null) {
      return Optional.empty();
    }
    ScriptRecord record = current.record.withEnabled(enabled, now());
    store.update(record);
    LoadedScript loaded = new LoadedScript(record, current.compiled, current.loadError,
        current.sequence);
    unschedule(current);
    put(loaded);
    schedule(loaded);
    return Optional.of(loaded);
  }

  private static final java.time.Duration RETENTION = java.time.Duration.ofDays(30);

  /** A random bearer reference, never a script id supplied by a recipient. */
  public String share(List<LoadedScript> scripts) {
    String token = java.util.UUID.randomUUID().toString().replace("-", "");
    List<Revision> versions = scripts.stream().map(LoadedScript::record)
        .map(r -> new Revision(r.id(), r.updatedAt())).toList();
    store.saveShare(new Share(token, scripts.getFirst().record().chatId(), versions, now()));
    return token;
  }

  public synchronized List<LoadedScript> shared(String token) {
    if (!token.matches("[0-9a-f]{32}")) return List.of();
    Share share = store.share(token).filter(s -> s.at().isAfter(now().minus(RETENTION)))
        .orElse(null);
    if (share == null) return List.of();
    List<LoadedScript> result = new ArrayList<>();
    for (Revision version : share.scripts()) {
      LoadedScript script = byId.get(version.id());
      if (script == null || !share.chatId().equals(script.record.chatId())
          || !Objects.equals(version.updatedAt(), script.record.updatedAt())) return List.of();
      result.add(script);
    }
    return List.copyOf(result);
  }

  /** Validate the whole feature before enabling any handler or schedule. */
  public synchronized List<LoadedScript> installShared(String chatId, long user, String token)
      throws LimitExceededException, ScriptCompileException {
    List<LoadedScript> scripts = shared(token);
    if (scripts.isEmpty()) throw new LimitExceededException("Ссылка устарела. Запросите новую.");
    if (list(chatId).size() + scripts.size() > properties.scripts().maxPerChat()) {
      throw new LimitExceededException("В чате не хватает места для всех скриптов");
    }
    String feature = scripts.getFirst().record.feature();
    if (feature != null && list(chatId).stream().anyMatch(s -> feature.equals(s.record.feature()))) {
      throw new LimitExceededException("В чате уже есть фича с таким названием. Проверьте /list");
    }
    List<LoadedScript> ready = new ArrayList<>();
    for (var script : scripts) {
      ScriptRecord original = script.record;
      validate(chatId, original.source(), null, user);
      Instant time = now();
      var copy = new ScriptRecord(null, chatId, original.engine(), original.source(), user,
          feature, original.name(), original.enabled(), "share", time, time);
      ready.add(new LoadedScript(copy, engine(copy.engine()).compile(copy, true), null, next()));
    }
    List<LoadedScript> installed = new ArrayList<>();
    try {
      for (var script : ready) {
        installed.add(new LoadedScript(store.insert(script.record), script.compiled, null, next()));
      }
      installed.forEach(this::put);
      installed.forEach(this::schedule);
      return installed;
    } catch (RuntimeException failure) {
      for (var script : installed) {
        store.delete(script.record.id());
        if (byId.containsKey(script.record.id())) remove(script);
      }
      throw failure;
    }
  }

  public synchronized void rememberMessage(String id, Integer messageId) {
    if (messageId == null || !byId.containsKey(id)) return;
    try {
      store.rememberMessage(id, messageId);
    } catch (RuntimeException e) {
      // Creating the script already succeeded. A missing backlink must not prompt a retry.
      LOGGER.warn("Could not record the original message for script {}", id);
    }
  }

  public List<Deleted> trash(String chatId) {
    Instant cutoff = now().minus(RETENTION);
    return store.trash(chatId).stream().filter(d -> d.at().isAfter(cutoff))
        .filter(d -> !byId.containsKey(d.id()))
        .sorted(Comparator.comparing(Deleted::at).reversed()).toList();
  }

  /** Only explicit user deletions go to the trash, never failed installs or AI revisions. */
  public synchronized Optional<Deleted> archive(LoadedScript expected, long user, String title) {
    String id = expected.record.id();
    if (byId.get(id) != expected) return Optional.empty();
    Deleted entry = new Deleted(id, expected.record, title, user, now(), store.originalMessage(id));
    store.archive(entry);
    delete(id);
    return Optional.of(entry);
  }

  /** A fresh id keeps stale destructive buttons from acting on a restored script. */
  public synchronized LoadedScript restore(String chatId, String id, long user)
      throws LimitExceededException, ScriptCompileException {
    Deleted entry = trash(chatId).stream().filter(d -> id.equals(d.id())).findFirst()
        .orElseThrow(() -> new LimitExceededException("Скрипта уже нет в корзине"));
    ScriptRecord r = entry.script();
    validate(chatId, r.source(), null, user);
    // Never run someone else's code with an administrator's privileges on a single tap.
    ScriptRecord copy = new ScriptRecord(null, chatId, r.engine(), r.source(), user, r.feature(),
        r.name(), r.enabled() && r.ownerId() == user, r.origin(), now(), now());
    CompiledScript compiled = engine(copy.engine()).compile(copy, true);
    var restored = new LoadedScript(store.insert(copy), compiled, null, next());
    put(restored);
    schedule(restored);
    store.forget(id);
    return restored;
  }

  public synchronized boolean delete(String id) {
    LoadedScript current = byId.get(id);
    if (current == null) {
      return false;
    }
    store.delete(id);
    remove(current);
    return true;
  }

  public synchronized int clear(String chatId) {
    List<LoadedScript> scripts = list(chatId);
    store.deleteByChat(chatId);
    scripts.forEach(this::remove);
    return scripts.size();
  }

  public synchronized int deleteFeature(String chatId, String feature) {
    List<LoadedScript> scripts = list(chatId).stream()
        .filter(s -> Objects.equals(feature, s.record.feature())).toList();
    scripts.forEach(s -> delete(s.record.id()));
    return scripts.size();
  }

  /** Check the writer's own budget so a copy or edit cannot inherit the author's allowance. */
  public int maxSourceLength(long writerId) {
    int base = properties.scripts().maxSourceLength();
    return writerId > 0 && permissions.isBotAdmin(writerId) ? Math.max(base, 60_000) : base;
  }

  private void validate(String chatId, String source, String replacingId, long writerId)
      throws LimitExceededException {
    if (source == null || source.isBlank()) {
      throw new LimitExceededException("Пустой скрипт");
    }
    int limit = maxSourceLength(writerId);
    if (source.length() > limit) {
      throw new LimitExceededException("Скрипт длиннее " + limit + " символов");
    }
    List<LoadedScript> existing = list(chatId);
    if (replacingId == null && existing.size() >= properties.scripts().maxPerChat()) {
      throw new LimitExceededException("В чате уже " + existing.size()
          + " скриптов, это максимум. Удалите ненужные через /list");
    }
    String normalized = normalize(source);
    for (LoadedScript s : existing) {
      if (!s.record.id().equals(replacingId) && normalize(s.record.source()).equals(normalized)) {
        throw new LimitExceededException("Скрипт уже существует");
      }
    }
  }

  private ScriptEngine engine(String id) {
    ScriptEngine engine = engines.get(id);
    if (engine == null) {
      throw new IllegalArgumentException("Unknown engine " + id);
    }
    return engine;
  }

  private void put(LoadedScript loaded) {
    LoadedScript previous = byId.put(loaded.record.id(), loaded);
    chats.compute(loaded.record.chatId(), (chat, list) -> {
      List<LoadedScript> copy = new ArrayList<>(list == null ? List.of() : list);
      if (previous != null) {
        copy.remove(previous);
      }
      copy.add(loaded);
      copy.sort(ORDER);
      return List.copyOf(copy);
    });
  }

  private void remove(LoadedScript loaded) {
    unschedule(loaded);
    byId.remove(loaded.record.id(), loaded);
    chats.computeIfPresent(loaded.record.chatId(), (chat, list) -> {
      List<LoadedScript> copy = new ArrayList<>(list);
      copy.remove(loaded);
      return copy.isEmpty() ? null : List.copyOf(copy);
    });
  }

  private static String normalize(String source) {
    return source == null ? "" : source.strip();
  }

  // ---------------------------------------------------------------- execution

  /**
   * Runs the chat's scripts in order until one of them stops the chain.
   *
   * @return true when at least one script handled the event
   */
  public boolean dispatch(ScriptEvent event) {
    boolean handled = false;
    for (LoadedScript script : list(event.chatId())) {
      if (!script.active()) {
        continue;
      }
      HandleResult result = execute(script, event, -1);
      if (result != HandleResult.SKIPPED) {
        handled = true;
      }
      if (result == HandleResult.STOP) {
        break;
      }
    }
    return handled;
  }

  private HandleResult execute(LoadedScript script, ScriptEvent event, int scheduleIndex) {
    long start = System.nanoTime();
    boolean failed = false;
    HandleResult result = HandleResult.SKIPPED;
    String previousMarker = SentMessages.begin(script.record.id());
    try {
      if (scheduleIndex >= 0) {
        script.compiled.runSchedule(scheduleIndex, event, services, script.record);
        result = HandleResult.CONTINUE;
      } else {
        result = script.compiled.handle(event, services, script.record);
      }
    } catch (Throwable e) {
      failed = true;
      reportError(script.record, e);
    } finally {
      SentMessages.end(previousMarker);
      long millis = (System.nanoTime() - start) / 1_000_000;
      if (failed || result != HandleResult.SKIPPED) {
        stats.recordExecution(event.chatId(), script.record.id(), millis, failed);
      }
    }
    return result;
  }

  public void reportError(ScriptRecord record, Throwable e) {
    String message = fullMessage(e);
    LOGGER.debug("Script {} failed in chat {}: {}", record.id(), record.chatId(), message, e);
    try {
      errors.append(new ScriptError(record.chatId(), record.id(), record.title(),
          message.length() > 1500 ? message.substring(0, 1500) + "..." : message, Instant.now()));
    } catch (Exception storeError) {
      LOGGER.warn("Could not store script error: {}", storeError.getMessage());
    }
  }

  static String fullMessage(Throwable throwable) {
    StringBuilder message = new StringBuilder();
    Throwable current = throwable;
    int depth = 0;
    while (current != null && depth++ < 5) {
      String part = current.getMessage() != null ? current.getMessage()
          : current.getClass().getSimpleName();
      if (message.indexOf(part) < 0) {
        if (!message.isEmpty()) {
          message.append("; ");
        }
        message.append(part);
      }
      current = current.getCause() == current ? null : current.getCause();
    }
    return message.toString();
  }

  // ---------------------------------------------------------------- scheduling

  /** Called when this instance becomes the leader: cron scripts start ticking. */
  public void startScheduling(AbsSender sender) {
    this.schedulingSender = sender;
    byId.values().forEach(this::schedule);
    LOGGER.info("Scheduling started for {} scripts",
        byId.values().stream().filter(LoadedScript::scheduled).count());
  }

  public void stopScheduling() {
    this.schedulingSender = null;
    byId.values().forEach(this::unschedule);
  }

  private void schedule(LoadedScript script) {
    AbsSender sender = schedulingSender;
    if (sender == null || !script.active() || !script.scheduled()) {
      return;
    }
    List<ScheduledFuture<?>> futures = new ArrayList<>();
    List<ScheduleSpec> specs = script.compiled.schedules();
    for (int i = 0; i < specs.size(); i++) {
      int index = i;
      futures.add(scheduler.schedule(() -> runScheduled(script, index, sender),
          specs.get(i).trigger()));
    }
    script.futures = futures;
  }

  private void runScheduled(LoadedScript script, int index, AbsSender sender) {
    if (byId.get(script.record.id()) != script || schedulingSender == null) {
      return; // replaced or deleted meanwhile
    }
    String chatId = script.record.chatId();
    ScriptEvent event = new ScriptEvent(ScriptEvent.Kind.SCHEDULE, chatId,
        new TelegramMessageEntity(new StaticMessage(chatId), null, sender));
    execute(script, event, index);
  }

  private void unschedule(LoadedScript script) {
    script.futures.forEach(f -> f.cancel(false));
    script.futures = List.of();
  }
}
