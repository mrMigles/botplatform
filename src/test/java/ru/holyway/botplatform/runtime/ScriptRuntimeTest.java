package ru.holyway.botplatform.runtime;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.scheduling.Trigger;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.bots.AbsSender;
import ru.holyway.botplatform.runtime.RuntimeTestSupport.Fixture;
import ru.holyway.botplatform.runtime.ScriptRuntime.LimitExceededException;
import ru.holyway.botplatform.runtime.ScriptRuntime.LoadedScript;
import ru.holyway.botplatform.scripting.engine.ScriptCompileException;
import ru.holyway.botplatform.scripting.engine.ScriptEvent;
import ru.holyway.botplatform.scripting.engine.groovy.GroovyDslEngine;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngine;
import ru.holyway.botplatform.storage.ScriptError;
import ru.holyway.botplatform.storage.ScriptRecord;
import ru.holyway.botplatform.storage.StatDelta;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.ScheduledFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static ru.holyway.botplatform.runtime.RuntimeTestSupport.CHAT;

class ScriptRuntimeTest {

  static final GroovyDslEngine GROOVY = new GroovyDslEngine();
  static final JsScriptEngine JS = new JsScriptEngine(RuntimeTestSupport.properties(100, 20000));

  static final String G = ScriptRecord.ENGINE_GROOVY;
  static final String J = ScriptRecord.ENGINE_JS;

  Fixture f;
  ScriptRuntime runtime;
  AbsSender sender;

  @AfterAll
  static void close() {
    JS.close();
  }

  @BeforeEach
  void setUp() {
    f = new Fixture(GROOVY, JS, 5, 500);
    runtime = f.runtime;
    sender = RuntimeTestSupport.sender();
  }

  LoadedScript create(String engine, String source) throws Exception {
    return runtime.create(CHAT, engine, source, 42, null, null, "chat");
  }

  ScriptEvent event(String text) {
    return new ScriptEvent(ScriptEvent.Kind.MESSAGE, CHAT,
        RuntimeTestSupport.entity(text, 42, sender));
  }

  /** Texts of all SendMessage calls, in order. */
  List<String> sent() throws Exception {
    ArgumentCaptor<SendMessage> captor = ArgumentCaptor.forClass(SendMessage.class);
    verify(sender, atLeast(0)).execute(captor.capture());
    return captor.getAllValues().stream().map(SendMessage::getText).toList();
  }

  // ---------------------------------------------------------------- create

  @Test
  void createPersistsAndActivates() throws Exception {
    LoadedScript s = create(G, "  script().when(any()).then(nothing())  ");
    assertNotNull(s.record().id());
    assertTrue(s.active());
    assertEquals("script().when(any()).then(nothing())", s.record().source());
    assertTrue(f.scripts.findById(s.record().id()).isPresent());
    assertSame(s, runtime.find(s.record().id()).orElseThrow());
    assertEquals(List.of(s), runtime.list(CHAT));
    assertTrue(runtime.hasScripts(CHAT));
    assertFalse(runtime.hasScripts("other"));
    assertEquals(1, runtime.all().size());
  }

  @Test
  void duplicatesRejectedIgnoringSurroundingWhitespace() throws Exception {
    create(G, "script().when(any()).then(nothing())");
    LimitExceededException e = assertThrows(LimitExceededException.class,
        () -> create(G, "\n script().when(any()).then(nothing()) \n"));
    assertTrue(e.getMessage().contains("уже существует"));
    assertEquals(1, f.scripts.findAll().size());
  }

  @Test
  void maxPerChatEnforcedPerChat() throws Exception {
    for (int i = 0; i < 5; i++) {
      create(G, "script().when(message.text.eq(\"" + i + "\")).then(nothing())");
    }
    assertThrows(LimitExceededException.class,
        () -> create(G, "script().when(message.text.eq(\"x\")).then(nothing())"));
    // another chat has its own quota
    assertNotNull(runtime.create("-1", G, "script().when(message.text.eq(\"x\")).then(nothing())",
        1, null, null, "chat"));
    assertEquals(5, f.scripts.findByChat(CHAT).size());
  }

  @Test
  void maxSourceLengthAndEmptySource() {
    String longSource = "script().when(any()).then(nothing())" + " ".repeat(10) + "//"
        + "x".repeat(600);
    assertThrows(LimitExceededException.class, () -> create(G, longSource));
    assertThrows(LimitExceededException.class, () -> create(G, "   "));
    assertThrows(LimitExceededException.class, () -> create(G, null));
    assertTrue(f.scripts.findAll().isEmpty());
  }

  @Test
  void largerSourceBudgetFollowsTheWriterAcrossEditsCopiesAndRestores() throws Exception {
    when(f.permissions.isBotAdmin(42)).thenReturn(true);
    String start = "on.message(m => {}) //";
    String source = start + "x".repeat(60_000 - start.length());
    assertThrows(LimitExceededException.class, () -> create(J, source + "x"));
    LoadedScript original = create(J, source);
    String id = original.record().id();
    assertThrows(LimitExceededException.class, () -> runtime.replace(id, source + "!", 43));
    assertThrows(LimitExceededException.class, () -> runtime.replace(id, source.substring(0, 501), 43));
    assertEquals(42, runtime.find(id).orElseThrow().record().ownerId());
    LoadedScript edited = runtime.replace(id, source.substring(0, 32000), 42);
    String token = runtime.share(List.of(edited));
    assertThrows(LimitExceededException.class, () -> runtime.installShared("-123", 43, token));
    assertEquals(1, runtime.installShared("-123", 42, token).size());
    runtime.archive(edited, 42, "test").orElseThrow();
    assertThrows(LimitExceededException.class, () -> runtime.restore(CHAT, id, 43));
    assertEquals(32000, runtime.restore(CHAT, id, 42).record().source().length());
  }

  @Test
  void compileErrorStoresNothing() {
    assertThrows(ScriptCompileException.class, () -> create(G, "script().when("));
    assertThrows(ScriptCompileException.class, () -> create(J, "const x = 1"));
    assertTrue(f.scripts.findAll().isEmpty());
    assertTrue(runtime.all().isEmpty());
    assertFalse(runtime.hasScripts(CHAT));
  }

  @Test
  void unknownEngineOnCreate() {
    assertThrows(IllegalArgumentException.class, () -> create("lua", "x"));
  }

  // ---------------------------------------------------------------- dispatch

  @Test
  void groovyDispatchFollowsOrder() throws Exception {
    create(G, "script().when(any()).then(message.send(\"B\")).order(2).stopable(false)");
    create(G, "script().when(any()).then(message.send(\"C\")).order(3).stopable(false)");
    create(G, "script().when(any()).then(message.send(\"A\")).order(1).stopable(false)");
    assertTrue(runtime.dispatch(event("hi")));
    assertEquals(List.of("A", "B", "C"), sent());
  }

  @Test
  void jsDispatchFollowsSetupOrder() throws Exception {
    create(J, "setup({order: 5}); on.text('hi', m => m.reply('late'), {stop: false})");
    create(J, "setup({order: 1}); on.text('hi', m => m.reply('early'), {stop: false})");
    assertTrue(runtime.dispatch(event("hi")));
    assertEquals(List.of("early", "late"), sent());
  }

  @Test
  void equalOrderKeepsCreationSequence() throws Exception {
    create(G, "script().when(any()).then(message.send(\"1\")).stopable(false)");
    create(G, "script().when(any()).then(message.send(\"2\")).stopable(false)");
    runtime.dispatch(event("hi"));
    assertEquals(List.of("1", "2"), sent());
  }

  @Test
  void firstStopScriptStopsTheChain() throws Exception {
    create(G, "script().when(any()).then(message.send(\"first\")).order(1)");
    create(G, "script().when(any()).then(message.send(\"second\")).order(2)");
    assertTrue(runtime.dispatch(event("hi")));
    assertEquals(List.of("first"), sent());
  }

  @Test
  void stopableFalseContinues() throws Exception {
    create(G, "script().when(any()).then(message.send(\"first\")).order(1).stopable(false)");
    create(G, "script().when(any()).then(message.send(\"second\")).order(2)");
    runtime.dispatch(event("hi"));
    assertEquals(List.of("first", "second"), sent());
  }

  @Test
  void nonMatchingScriptDoesNotHandle() throws Exception {
    create(G, "script().when(message.text.eq(\"yes\")).then(message.send(\"ok\"))");
    assertFalse(runtime.dispatch(event("no")));
    assertTrue(runtime.dispatch(event("yes")));
    assertEquals(List.of("ok"), sent());
  }

  @Test
  void dispatchOnlyUsesScriptsOfTheEventChat() throws Exception {
    runtime.create("-777", G, "script().when(any()).then(message.send(\"other\"))", 1, null,
        null, "chat");
    assertFalse(runtime.dispatch(event("hi")));
    assertEquals(List.of(), sent());
  }

  @Test
  void disabledScriptIsSkippedAndPersisted() throws Exception {
    LoadedScript s = create(G, "script().when(any()).then(message.send(\"x\"))");
    LoadedScript off = runtime.setEnabled(s.record().id(), false).orElseThrow();
    assertFalse(off.active());
    assertFalse(f.scripts.findById(s.record().id()).orElseThrow().enabled());
    assertFalse(runtime.dispatch(event("hi")));
    assertEquals(List.of(), sent());

    runtime.setEnabled(s.record().id(), true);
    assertTrue(runtime.dispatch(event("hi")));
    assertEquals(List.of("x"), sent());
    assertTrue(runtime.setEnabled("nope", true).isEmpty());
  }

  @Test
  void enabledFalseInSourceIsSkipped() throws Exception {
    LoadedScript s = create(G, "script().when(any()).then(message.send(\"x\")).enabled(false)");
    assertTrue(s.record().enabled());
    assertFalse(s.compiled().enabledInSource());
    assertFalse(s.active());
    assertFalse(runtime.dispatch(event("hi")));
    assertEquals(List.of(), sent());
  }

  @Test
  void failingScriptRecordsErrorAndNextScriptStillRuns() throws Exception {
    LoadedScript bad = create(J, "setup({order: 1}); on.text('hi', m => { throw new Error('boom') },"
        + " {stop: false})");
    create(G, "script().when(any()).then(message.send(\"after\")).order(2)");
    assertTrue(runtime.dispatch(event("hi")));
    assertEquals(List.of("after"), sent());

    List<ScriptError> errors = f.errors.recentForScript(bad.record().id(), 10);
    assertEquals(1, errors.size());
    assertEquals(CHAT, errors.get(0).chatId());
    assertTrue(errors.get(0).message().contains("boom"), errors.get(0).message());

    List<StatDelta> stats = f.stats.pendingSnapshot();
    StatDelta delta = stats.stream().filter(d -> d.scriptId().equals(bad.record().id()))
        .findFirst().orElseThrow();
    assertEquals(1, delta.executions());
    assertEquals(1, delta.errors());
  }

  @Test
  void successfulExecutionIsCountedWithoutErrors() throws Exception {
    LoadedScript s = create(G, "script().when(message.text.eq(\"hi\")).then(message.send(\"x\"))");
    runtime.dispatch(event("hi"));
    runtime.dispatch(event("other")); // skipped: not counted
    StatDelta delta = f.stats.pendingSnapshot().stream()
        .filter(d -> d.scriptId().equals(s.record().id())).findFirst().orElseThrow();
    assertEquals(1, delta.executions());
    assertEquals(0, delta.errors());
  }

  // ---------------------------------------------------------------- replace / delete

  @Test
  void replaceSwapsSourceAndKeepsId() throws Exception {
    LoadedScript s = create(G, "script().when(any()).then(message.send(\"old\"))");
    LoadedScript r = runtime.replace(s.record().id(),
        " script().when(any()).then(message.send(\"new\")) ");
    assertEquals(s.record().id(), r.record().id());
    assertEquals("script().when(any()).then(message.send(\"new\"))", r.record().source());
    assertEquals(1, runtime.list(CHAT).size());
    assertEquals(r.record().source(), f.scripts.findById(s.record().id()).orElseThrow().source());
    runtime.dispatch(event("hi"));
    assertEquals(List.of("new"), sent());
  }

  @Test
  void codeRewrittenBySomebodyElseBecomesTheirs() throws Exception {
    LoadedScript s = create(J, "on.text('a', m => m.reply('a'))");
    assertEquals(42, runtime.replace(s.record().id(), "on.text('b', m => m.reply('b'))", 42)
        .record().ownerId());
    LoadedScript edited = runtime.replace(s.record().id(), "on.text('c', m => m.reply('c'))", 7);
    assertEquals(7, edited.record().ownerId());
    assertEquals(7, f.scripts.findById(s.record().id()).orElseThrow().ownerId());
    LoadedScript legacy = runtime.create(CHAT, J, "on.text('d', m => m.reply('d'))", 0, null,
        null, "chat");
    // a legacy script without an author is adopted by whoever rewrites it
    assertEquals(7, runtime.replace(legacy.record().id(), "on.text('e', m => m.reply('e'))", 7)
        .record().ownerId());
    // system edits (editor 0) keep the author
    assertEquals(7, runtime.replace(legacy.record().id(), "on.text('f', m => m.reply('f'))", 0)
        .record().ownerId());
  }

  @Test
  void botMessagesRememberTheScriptThatSentThem() throws Exception {
    ru.holyway.botplatform.storage.memory.MemorySentMessageStore store =
        new ru.holyway.botplatform.storage.memory.MemorySentMessageStore();
    SentMessages.install(store);
    try {
      LoadedScript js = create(J, "on.text('ping', m => m.reply('pong'))");
      LoadedScript groovy = create(G,
          "script().when(message.text.eq(\"hey\")).then(message.send(\"ho\"))");
      ArgumentCaptor<SendMessage> captor = ArgumentCaptor.forClass(SendMessage.class);
      runtime.dispatch(event("ping"));
      runtime.dispatch(event("hey"));
      verify(sender, atLeast(2)).execute(captor.capture());
      // the mocked sender numbers messages in order; look both up by the ids it returned
      java.util.List<String> owners = new java.util.ArrayList<>();
      for (long id = 1000; id < 1050; id++) {
        store.scriptFor(CHAT, id).ifPresent(owners::add);
      }
      assertEquals(List.of(js.record().id(), groovy.record().id()), owners);
    } finally {
      SentMessages.install(null);
    }
  }

  @Test
  void dollarNeverInterpolatesSoEnvCanNotLeak() throws Exception {
    // '$' is escaped before parsing and Groovy treats a \\u0024 escape as a plain character
    create(G, "script().when(any()).then(message.send(text(\"a=${System.getenv()} "
        + "b=\\u0024{System.getenv('PATH')}\")))");
    runtime.dispatch(event("hi"));
    assertEquals(List.of("a=${System.getenv()} b=${System.getenv('PATH')}"), sent());
  }

  @Test
  void replaceWithBrokenSourceKeepsOld() throws Exception {
    LoadedScript s = create(G, "script().when(any()).then(message.send(\"old\"))");
    assertThrows(ScriptCompileException.class, () -> runtime.replace(s.record().id(), "script().when("));
    assertEquals(s.record().source(), runtime.find(s.record().id()).orElseThrow().record().source());
    assertEquals(s.record().source(), f.scripts.findById(s.record().id()).orElseThrow().source());
  }

  @Test
  void replaceMissingAndDuplicateOfAnother() throws Exception {
    assertThrows(IllegalArgumentException.class, () -> runtime.replace("zzz", "script()"));
    LoadedScript a = create(G, "script().when(any()).then(message.send(\"a\"))");
    create(G, "script().when(any()).then(message.send(\"b\"))");
    assertThrows(LimitExceededException.class,
        () -> runtime.replace(a.record().id(), "script().when(any()).then(message.send(\"b\"))"));
    // replacing with identical source of itself is fine
    assertNotNull(runtime.replace(a.record().id(), a.record().source()));
  }

  @Test
  void replaceWorksWhenChatIsFull() throws Exception {
    LoadedScript first = null;
    for (int i = 0; i < 5; i++) {
      LoadedScript s = create(G, "script().when(message.text.eq(\"" + i + "\")).then(nothing())");
      first = first == null ? s : first;
    }
    assertNotNull(runtime.replace(first.record().id(),
        "script().when(message.text.eq(\"changed\")).then(nothing())"));
  }

  @Test
  void deleteRemovesEverywhere() throws Exception {
    LoadedScript s = create(G, "script().when(any()).then(message.send(\"x\"))");
    assertTrue(runtime.delete(s.record().id()));
    assertFalse(runtime.delete(s.record().id()));
    assertTrue(runtime.find(s.record().id()).isEmpty());
    assertTrue(f.scripts.findById(s.record().id()).isEmpty());
    assertFalse(runtime.hasScripts(CHAT));
    assertFalse(runtime.dispatch(event("hi")));
  }

  @Test
  void clearRemovesOnlyThatChat() throws Exception {
    create(G, "script().when(any()).then(message.send(\"1\"))");
    create(G, "script().when(any()).then(message.send(\"2\"))");
    LoadedScript other = runtime.create("-9", G, "script().when(any()).then(nothing())", 1, null,
        null, "chat");
    assertEquals(2, runtime.clear(CHAT));
    assertFalse(runtime.hasScripts(CHAT));
    assertTrue(f.scripts.findByChat(CHAT).isEmpty());
    assertTrue(runtime.find(other.record().id()).isPresent());
    assertEquals(0, runtime.clear(CHAT));
  }

  @Test
  void deleteFeatureRemovesOnlyThatFeature() throws Exception {
    runtime.create(CHAT, G, "script().when(any()).then(message.send(\"1\"))", 1, "weather", null, "ai");
    runtime.create(CHAT, G, "script().when(any()).then(message.send(\"2\"))", 1, "weather", null, "ai");
    LoadedScript keep = runtime.create(CHAT, G, "script().when(any()).then(message.send(\"3\"))", 1,
        "jokes", null, "ai");
    LoadedScript plain = create(G, "script().when(any()).then(message.send(\"4\"))");
    assertEquals(2, runtime.deleteFeature(CHAT, "weather"));
    assertEquals(List.of(keep.record().id(), plain.record().id()).stream().sorted().toList(),
        runtime.list(CHAT).stream().map(s -> s.record().id()).sorted().toList());
    assertEquals(0, runtime.deleteFeature(CHAT, "weather"));
    assertEquals(0, runtime.deleteFeature(CHAT, "nonexistent"));
  }

  @Test
  void findBySourceNormalizes() throws Exception {
    LoadedScript s = create(G, "script().when(any()).then(nothing())");
    assertEquals(s, runtime.findBySource(CHAT, "\n script().when(any()).then(nothing()) ").orElseThrow());
    assertTrue(runtime.findBySource("-1", s.record().source()).isEmpty());
    assertTrue(runtime.findBySource(CHAT, "other").isEmpty());
    assertTrue(runtime.findBySource(CHAT, null).isEmpty());
  }

  // ---------------------------------------------------------------- loadAll

  ScriptRecord stored(String engine, String source) {
    return f.scripts.insert(new ScriptRecord(null, CHAT, engine, source, 7, null, null, true,
        "migration", Instant.now(), Instant.now()));
  }

  @Test
  void loadAllLoadsHealthyScripts() throws Exception {
    stored(G, "script().when(any()).then(message.send(\"ok\"))");
    stored(J, "on.text('hi', m => m.reply('js'))");
    runtime.loadAll();
    assertEquals(2, runtime.list(CHAT).size());
    assertTrue(runtime.list(CHAT).stream().allMatch(s -> s.loadError() == null && !s.legacyUnsafe()));
    assertTrue(runtime.dispatch(event("hi")));
  }

  @Test
  void loadAllFlagsLegacyOnlyScriptButKeepsItActive() {
    ScriptRecord r = stored(G, "script().when(any()).then(sout(message.class))");
    runtime.loadAll();
    LoadedScript s = runtime.find(r.id()).orElseThrow();
    assertNull(s.loadError());
    assertTrue(s.legacyUnsafe(), "should only pass the legacy validator");
    assertNotNull(s.compiled());
    assertTrue(s.active());
  }

  @Test
  void loadAllBrokenScriptHasErrorAndNeverRuns() throws Exception {
    ScriptRecord broken = stored(G, "script().when(");
    stored(G, "script().when(any()).then(message.send(\"healthy\"))");
    runtime.loadAll();
    LoadedScript s = runtime.find(broken.id()).orElseThrow();
    assertNotNull(s.loadError());
    assertNull(s.compiled());
    assertFalse(s.active());
    assertFalse(s.legacyUnsafe());
    assertFalse(s.scheduled());
    assertTrue(runtime.dispatch(event("hi")));
    assertEquals(List.of("healthy"), sent());
    assertTrue(f.errors.recentForScript(broken.id(), 5).isEmpty());
  }

  @Test
  void loadAllUnknownEngineIsLoadError() {
    ScriptRecord r = stored("lua", "print('x')");
    runtime.loadAll();
    LoadedScript s = runtime.find(r.id()).orElseThrow();
    assertNotNull(s.loadError());
    assertTrue(s.loadError().contains("lua"));
    assertFalse(s.active());
  }

  @Test
  void brokenScriptCanStillBeDeletedAndReplaced() throws Exception {
    ScriptRecord broken = stored(G, "script().when(");
    runtime.loadAll();
    LoadedScript fixed = runtime.replace(broken.id(), "script().when(any()).then(nothing())");
    assertNull(fixed.loadError());
    assertTrue(fixed.active());
    assertTrue(runtime.delete(broken.id()));
  }

  @Test
  void loadAllOrdersByScriptOrder() throws Exception {
    stored(G, "script().when(any()).then(message.send(\"B\")).order(9).stopable(false)");
    stored(G, "script().when(any()).then(message.send(\"A\")).order(1).stopable(false)");
    runtime.loadAll();
    runtime.dispatch(event("hi"));
    assertEquals(List.of("A", "B"), sent());
  }

  // ---------------------------------------------------------------- scheduling

  @SuppressWarnings("unchecked")
  ScheduledFuture<Object> future() {
    return mock(ScheduledFuture.class);
  }

  @Test
  void startSchedulingSchedulesCronScriptsOnly() throws Exception {
    create(G, "script().when(cron(\"0 9 * * *\")).then(message.send(\"tick\"))");
    create(G, "script().when(any()).then(nothing())");
    create(J, "every('5m', () => chat.send('js-tick')); cron('0 9 * * *', () => chat.send('c'))");
    ScheduledFuture<Object> fut = future();
    doReturn(fut).when(f.scheduler).schedule(any(Runnable.class), any(Trigger.class));

    runtime.startScheduling(sender);
    // 1 groovy cron + 2 js schedules
    verify(f.scheduler, times(3)).schedule(any(Runnable.class), any(Trigger.class));

    runtime.stopScheduling();
    verify(fut, times(3)).cancel(false);
  }

  @Test
  void scheduledRunnableExecutesScriptWithSender() throws Exception {
    create(G, "script().when(cron(\"0 9 * * *\")).then(message.send(\"tick\"))");
    doReturn(future()).when(f.scheduler).schedule(any(Runnable.class), any(Trigger.class));
    runtime.startScheduling(sender);
    ArgumentCaptor<Runnable> captor = ArgumentCaptor.forClass(Runnable.class);
    verify(f.scheduler).schedule(captor.capture(), any(Trigger.class));
    captor.getValue().run();
    assertEquals(List.of("tick"), sent());

    runtime.stopScheduling();
    captor.getValue().run(); // after leadership loss nothing more is sent
    assertEquals(List.of("tick"), sent());
  }

  @Test
  void scriptsCreatedWhileNotLeaderAreNotScheduledUntilStart() throws Exception {
    create(G, "script().when(cron(\"0 9 * * *\")).then(message.send(\"tick\"))");
    verify(f.scheduler, never()).schedule(any(Runnable.class), any(Trigger.class));
    doReturn(future()).when(f.scheduler).schedule(any(Runnable.class), any(Trigger.class));
    runtime.startScheduling(sender);
    verify(f.scheduler, times(1)).schedule(any(Runnable.class), any(Trigger.class));
  }

  @Test
  void scriptsCreatedWhileLeaderAreScheduledAndCancelledOnDelete() throws Exception {
    ScheduledFuture<Object> fut = future();
    doReturn(fut).when(f.scheduler).schedule(any(Runnable.class), any(Trigger.class));
    runtime.startScheduling(sender);
    LoadedScript s = create(G, "script().when(cron(\"0 9 * * *\")).then(message.send(\"tick\"))");
    verify(f.scheduler, times(1)).schedule(any(Runnable.class), any(Trigger.class));
    runtime.delete(s.record().id());
    verify(fut).cancel(false);
  }

  @Test
  void disablingCancelsAndEnablingReschedules() throws Exception {
    ScheduledFuture<Object> fut = future();
    doReturn(fut).when(f.scheduler).schedule(any(Runnable.class), any(Trigger.class));
    runtime.startScheduling(sender);
    LoadedScript s = create(G, "script().when(cron(\"0 9 * * *\")).then(message.send(\"tick\"))");
    runtime.setEnabled(s.record().id(), false);
    verify(fut).cancel(false);
    verify(f.scheduler, times(1)).schedule(any(Runnable.class), any(Trigger.class));
    runtime.setEnabled(s.record().id(), true);
    verify(f.scheduler, times(2)).schedule(any(Runnable.class), any(Trigger.class));
  }

  @Test
  void replaceReschedulesAndStaleRunnableDoesNothing() throws Exception {
    ScheduledFuture<Object> fut = future();
    doReturn(fut).when(f.scheduler).schedule(any(Runnable.class), any(Trigger.class));
    runtime.startScheduling(sender);
    LoadedScript s = create(G, "script().when(cron(\"0 9 * * *\")).then(message.send(\"old\"))");
    ArgumentCaptor<Runnable> first = ArgumentCaptor.forClass(Runnable.class);
    verify(f.scheduler).schedule(first.capture(), any(Trigger.class));
    runtime.replace(s.record().id(), "script().when(cron(\"0 10 * * *\")).then(message.send(\"new\"))");
    verify(fut).cancel(false);
    verify(f.scheduler, times(2)).schedule(any(Runnable.class), any(Trigger.class));
    first.getValue().run();
    assertEquals(List.of(), sent());
  }

  @Test
  void failingScheduledScriptIsLogged() throws Exception {
    LoadedScript s = create(J, "every('5m', () => { throw new Error('tick-fail') })");
    doReturn(future()).when(f.scheduler).schedule(any(Runnable.class), any(Trigger.class));
    runtime.startScheduling(sender);
    ArgumentCaptor<Runnable> captor = ArgumentCaptor.forClass(Runnable.class);
    verify(f.scheduler).schedule(captor.capture(), any(Trigger.class));
    captor.getValue().run();
    List<ScriptError> errors = f.errors.recentForScript(s.record().id(), 5);
    assertEquals(1, errors.size());
    assertTrue(errors.get(0).message().contains("tick-fail"));
  }

  // ---------------------------------------------------------------- fullMessage

  @Test
  void fullMessageJoinsCauseChainWithoutDuplicates() {
    Throwable t = new RuntimeException("outer",
        new IllegalStateException("middle", new RuntimeException("outer")));
    assertEquals("outer; middle", ScriptRuntime.fullMessage(t));
  }

  @Test
  void fullMessageUsesClassNameWhenNoMessage() {
    assertEquals("NullPointerException", ScriptRuntime.fullMessage(new NullPointerException()));
    assertEquals("a; IllegalStateException",
        ScriptRuntime.fullMessage(new RuntimeException("a", new IllegalStateException())));
  }

  @Test
  void fullMessageSingleAndDepthLimited() {
    assertEquals("only", ScriptRuntime.fullMessage(new RuntimeException("only")));
    Throwable t = new RuntimeException("m0");
    for (int i = 1; i < 10; i++) {
      t = new RuntimeException("m" + (i + 0), t); // m9 .. outermost, m0 innermost
    }
    String message = ScriptRuntime.fullMessage(t);
    assertEquals(5, message.split("; ").length);
  }

  @Test
  void reportErrorTruncatesLongMessages() throws Exception {
    LoadedScript s = create(G, "script().when(any()).then(nothing())");
    runtime.reportError(s.record(), new RuntimeException("x".repeat(3000)));
    String stored = f.errors.recentForScript(s.record().id(), 1).get(0).message();
    assertEquals(1503, stored.length());
    assertTrue(stored.endsWith("..."));
  }
}
