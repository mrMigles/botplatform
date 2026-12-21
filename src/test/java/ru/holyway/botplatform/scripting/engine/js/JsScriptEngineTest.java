package ru.holyway.botplatform.scripting.engine.js;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.stickers.Sticker;
import ru.holyway.botplatform.config.BotProperties;
import ru.holyway.botplatform.runtime.IsolatedScriptServices;
import ru.holyway.botplatform.scripting.ScriptLimitException;
import ru.holyway.botplatform.scripting.engine.HandleResult;
import ru.holyway.botplatform.scripting.engine.ScriptCompileException;
import ru.holyway.botplatform.scripting.engine.ScriptEvent;
import ru.holyway.botplatform.scripting.http.ScriptHttpClient;
import ru.holyway.botplatform.storage.ScriptRecord;
import ru.holyway.botplatform.telegram.TelegramMessageEntity;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class JsScriptEngineTest {

  static final String CHAT = "-100500";
  static JsScriptEngine engine = new JsScriptEngine(properties(Duration.ofSeconds(5), 200_000));

  RecordingChatGateway gateway;
  IsolatedScriptServices services;

  public static BotProperties properties(Duration timeout, long statements) {
    return new BotProperties(new BotProperties.Telegram("TestBot", "t"), "memory", "", "",
        "Europe/Moscow", new BotProperties.Workers(1, 10),
        new BotProperties.Scripts(100, 20000, timeout, statements, 100_000, 10,
            new BotProperties.Http(Duration.ofSeconds(1), Duration.ofSeconds(1), 1000, false,
                java.util.List.of())),
        new BotProperties.Ha(false, "", Duration.ofSeconds(30), Duration.ofSeconds(10)),
        new BotProperties.Ai("", "", "", "openai", 3, true, 1000, Duration.ofSeconds(10),
            Duration.ofMinutes(10), 10, 2, 10,
            new BotProperties.Ai.Max("", 32000, Duration.ofMinutes(10))),
        new BotProperties.Web("http://localhost:8080", Duration.ofDays(30), Duration.ofMinutes(10), false, true));
  }

  @AfterAll
  static void close() {
    engine.close();
  }

  @BeforeEach
  void setUp() {
    gateway = new RecordingChatGateway();
    services = new IsolatedScriptServices(null, 10);
  }

  static ScriptRecord record(String source) {
    return new ScriptRecord("s1", CHAT, ScriptRecord.ENGINE_JS, source, 42, null, null, true,
        "chat", Instant.now(), Instant.now());
  }

  static Message message(String text) {
    Message m = new Message();
    m.setMessageId(7);
    m.setText(text);
    Chat chat = new Chat();
    chat.setId(Long.parseLong(CHAT));
    chat.setType("supergroup");
    chat.setTitle("Test chat");
    m.setChat(chat);
    User from = new User();
    from.setId(42L);
    from.setFirstName("Вася");
    from.setUserName("vasya");
    from.setIsBot(false);
    m.setFrom(from);
    return m;
  }

  JsCompiledScript compile(String source) throws ScriptCompileException {
    return (JsCompiledScript) engine.compile(record(source), true);
  }

  HandleResult run(JsCompiledScript script, Message message) {
    ScriptEvent event = new ScriptEvent(ScriptEvent.Kind.MESSAGE, CHAT,
        new TelegramMessageEntity(message, null, null));
    if (!script.mayHandle(event)) {
      return HandleResult.SKIPPED;
    }
    return script.run(event, services, record("x"), gateway, call ->
        new ScriptHttpClient.HttpResult(200, "{\"rate\": 90.5}", Map.of())).result();
  }

  @Test
  void textExactMatchIgnoresCase() throws Exception {
    JsCompiledScript script = compile("on.text('привет', m => m.reply(`Привет, ${m.from.name}!`))");
    assertEquals(HandleResult.STOP, run(script, message("  ПРИВЕТ ")));
    assertEquals(1, gateway.actions().size());
    RecordingChatGateway.Action action = gateway.actions().get(0);
    assertEquals("send", action.type());
    assertEquals("Привет, Вася!", action.text());
    assertEquals(7, action.options().replyTo());
    assertEquals(HandleResult.SKIPPED, run(script, message("привет всем")));
  }

  @Test
  void chatSecretsAreHiddenFromScriptsOfOrdinaryMembers() throws Exception {
    JsCompiledScript script = compile("on.text('s', m => m.reply(String(secrets.get('KEY'))))");
    ru.holyway.botplatform.storage.memory.MemorySecretStore store =
        new ru.holyway.botplatform.storage.memory.MemorySecretStore();
    store.put(CHAT, "KEY", "chat-value");
    boolean[] admin = {false};
    services = new IsolatedScriptServices(store, 10) {
      @Override
      public boolean mayReadChatSecrets(String chatId, long ownerId) {
        return admin[0];
      }
    };
    run(script, message("s"));
    admin[0] = true;
    run(script, message("s"));
    store.put("42", "KEY", "personal-value");
    admin[0] = false;
    run(script, message("s"));
    assertEquals(List.of("null", "chat-value", "personal-value"), gateway.actions().stream()
        .map(RecordingChatGateway.Action::text).toList());
  }

  @Test
  void sandboxLeaksNothing() throws Exception {
    JsCompiledScript script = compile("""
        on.text('x', m => {
          const probes = {
            process: () => typeof process === 'undefined' ? 'blocked' : JSON.stringify(process.env),
            javaType: () => Java.type('java.lang.System').getenv(),
            packages: () => Packages.java.lang.System.getenv(),
            polyglot: () => Polyglot.eval('js', '1'),
            polyglotImport: () => Polyglot.import('x'),
            loadFile: () => load('/etc/hostname'),
            loadEnviron: () => load('/proc/self/environ'),
            loadUrl: () => load('https://example.com/x.js'),
            require: () => require('fs'),
            dynamicImport: () => { import('fs'); return 'blocked'; },
            readFile: () => readFully('/etc/hostname'),
            quit: () => { quit(); return 'LEAK'; },
            hostGlobal: () => Object.getOwnPropertyNames(globalThis)
                .filter(n => /^(host|Java|Packages|Polyglot|load|loadWithNewGlobal|print|printErr|quit|exit|readline|readFully|read|Graal)$/.test(n)).join(',') || 'blocked',
            functionCtor: () => { const g = Function('return this')(); return g.host || g.Java || g.process ? 'LEAK' : 'blocked'; },
            constructorChain: () => { const g = (() => {}).constructor('return globalThis')(); return g.host ? 'LEAK' : 'blocked'; },
            hostReflection: () => { const r = store; return r && r.getClass ? 'LEAK' : 'blocked'; },
            errorStack: () => { try { null.x } catch (e) { return /java|\\.class|org\\.graalvm/i.test(String(e.stack)) ? 'LEAK' : 'blocked'; } },
          };
          const out = [];
          for (const k in probes) {
            try {
              const r = probes[k]();
              out.push(k + '=' + (r === 'blocked' ? 'blocked' : 'LEAK:' + String(r).slice(0, 60)));
            } catch (e) {
              out.push(k + '=blocked');
            }
          }
          m.reply(out.join(';'));
        })
        """);
    run(script, message("x"));
    String result = gateway.actions().get(0).text();
    assertFalse(result.contains("LEAK"), result);
    assertEquals(17, result.split(";").length, result);
  }

  @Test
  void regexAndMatchGroups() throws Exception {
    JsCompiledScript script = compile("on.text(/^roll (\\d+)$/i, m => m.reply('n=' + m.match[1]))");
    run(script, message("roll 20"));
    assertEquals("n=20", gateway.actions().get(0).text());
  }

  @Test
  void wordBoundariesWorkForCyrillic() throws Exception {
    JsCompiledScript script = compile(
        "on.text(/\\bкот(ик)?\\b/i, m => m.reply('кот:' + m.match[0])); "
            + "on.text(/^(привет|hello)\\b/i, m => m.reply('hi')); "
            + "on.text(/[\\b]x/, m => m.reply('backspace class untouched'))");
    run(script, message("у меня Котик спит"));
    assertEquals(HandleResult.SKIPPED, run(script, message("котлета")));
    run(script, message("Привет всем"));
    assertEquals(HandleResult.SKIPPED, run(script, message("приветик")));
    assertEquals(List.of("кот:Котик", "hi"), gateway.actions().stream()
        .map(RecordingChatGateway.Action::text).toList());
  }

  @Test
  void commandsWithArgsAndBotSuffix() throws Exception {
    JsCompiledScript script = compile("on.command(['usd','dollar'], m => m.reply(m.command + ':' + m.args))");
    run(script, message("/usd@TestBot 100 rub"));
    run(script, message("/dollar"));
    assertEquals(HandleResult.SKIPPED, run(script, message("/usd@OtherBot")));
    assertEquals(List.of("usd:100 rub", "dollar:"), gateway.actions().stream()
        .map(RecordingChatGateway.Action::text).toList());
  }

  @Test
  void httpStoreAndJson() throws Exception {
    JsCompiledScript script = compile("""
        on.command('rate', m => {
          const r = http.get('https://example.com/rate')
          store.setJson('last', {rate: r.json().rate})
          const n = store.incr('calls')
          m.reply(`${store.getJson('last').rate} ${n} ${r.ok}`)
        })""");
    run(script, message("/rate"));
    run(script, message("/rate"));
    assertEquals("90.5 2 true", gateway.actions().get(1).text());
  }

  @Test
  void callbacksWithPrefixAndAnswer() throws Exception {
    JsCompiledScript script = compile("""
        on.command('vote', m => chat.send('Голосуй', {buttons: [[{text: '👍', data: 'vote:yes'}]]}))
        on.callback('vote:', q => { q.answer('Принято ' + q.payload); q.message.edit('Итог: ' + q.payload) })""");
    run(script, message("/vote"));
    assertEquals("vote:yes", gateway.actions().get(0).options().buttons().get(0).get(0).data());

    CallbackQuery query = new CallbackQuery();
    query.setId("cb1");
    query.setData("vote:yes");
    query.setFrom(message("x").getFrom());
    Message botMessage = message("Голосуй");
    query.setMessage(botMessage);
    TelegramMessageEntity entity = new TelegramMessageEntity(botMessage, query, null);
    ScriptEvent event = new ScriptEvent(ScriptEvent.Kind.CALLBACK, CHAT, entity);
    assertTrue(script.mayHandle(event));
    script.run(event, services, record("x"), gateway, null);
    assertTrue(entity.isCallbackAnswered());
    assertEquals(List.of("send", "answer_callback", "edit"), gateway.actions().stream()
        .map(RecordingChatGateway.Action::type).toList());
  }

  @Test
  void stickersFilterAndStopOption() throws Exception {
    JsCompiledScript script = compile("on.sticker('😀', m => m.replySticker('CAT'), {stop: false})");
    Message m = message(null);
    Sticker sticker = new Sticker();
    sticker.setFileId("F1");
    sticker.setEmoji("😀");
    m.setSticker(sticker);
    assertEquals(HandleResult.CONTINUE, run(script, m));
    assertEquals("CAT", gateway.actions().get(0).text());
  }

  @Test
  void schedulesAreRegistered() throws Exception {
    JsCompiledScript script = compile("""
        every('5m', () => chat.send('tick'))
        cron('0 9 * * 1-5', ({chat}) => chat.send('утро'), {tz: 'Europe/Moscow'})""");
    assertEquals(2, script.schedules().size());
    ScriptEvent event = new ScriptEvent(ScriptEvent.Kind.SCHEDULE, CHAT,
        new TelegramMessageEntity(message(null), null, null));
    script.runSchedule(1, event, services, record("x"), gateway, null);
    assertEquals("утро", gateway.actions().get(0).text());
    assertThrows(ScriptCompileException.class, () -> compile("cron('99 * * * *', () => 1)"));
    assertThrows(ScriptCompileException.class, () -> compile("every('soon', () => 1)"));
    assertThrows(ScriptCompileException.class,
        () -> compile("cron('0 9 * * *', () => 1, {tz: 'Mars/Base'})"));
  }

  @Test
  void scriptMustRegisterSomething() {
    assertThrows(ScriptCompileException.class, () -> compile("const x = 1"));
  }

  @Test
  void topLevelSideEffectsAreForbidden() {
    ScriptCompileException e = assertThrows(ScriptCompileException.class,
        () -> compile("chat.send('spam'); on.text('a', m => 1)"));
    assertTrue(e.getMessage().contains("обработчика"), e.getMessage());
    assertThrows(ScriptCompileException.class,
        () -> compile("http.get('https://x'); on.text('a', m => 1)"));
    assertThrows(ScriptCompileException.class,
        () -> compile("store.get('a'); on.text('a', m => 1)"));
  }

  @Test
  void typingIsScopedToOneHandlerAndStopsBeforeReply() throws Exception {
    var active = new java.util.concurrent.atomic.AtomicBoolean();
    gateway = new RecordingChatGateway() {
      @Override public Runnable startTyping(String chatId) {
        assertEquals(CHAT, chatId);
        super.startTyping(chatId);
        active.set(true);
        return () -> active.set(false);
      }

      @Override public int send(String chatId, String text, SendOptions options) {
        assertFalse(active.get());
        return super.send(chatId, text, options);
      }
    };
    run(compile("on.message(m => { chat.typing(); chat.typing(); m.reply('ok'); chat.typing() })"),
        message("hi"));
    assertEquals(List.of("typing", "send"),
        gateway.actions().stream().map(RecordingChatGateway.Action::type).toList());
    run(compile("on.message(m => chat.typing())"), message("hi"));
    assertFalse(active.get());
    var broken = compile("on.message(m => { chat.typing(); throw Error('oops') })");
    assertThrows(RuntimeException.class, () -> run(broken, message("hi")));
    assertFalse(active.get());
    assertEquals(4, gateway.actions().size());
  }

  @Test
  void typingRequiresHandleAndConsumesActions() throws Exception {
    assertThrows(ScriptCompileException.class, () -> compile("chat.typing(); on.message(m=>1)"));
    var filter = compile("on.message(m => { chat.typing(); return true }, m => 1)");
    assertThrows(IllegalStateException.class, () -> run(filter, message("hi")));
    var other = compile("on.message(m => bot.chat('42').typing())");
    assertThrows(RuntimeException.class, () -> run(other, message("hi")));
    assertTrue(gateway.actions().isEmpty());
    var spam = compile("on.message(m => { for(let i=0;i<11;i++) chat.typing() })");
    assertThrows(ScriptLimitException.class, () -> run(spam, message("hi")));
    assertEquals(1, gateway.actions().size());
  }

  @Test
  void filtersCanNotAct() throws Exception {
    JsCompiledScript script = compile("on.message(m => { chat.send('x'); return true }, m => 1)");
    assertThrows(IllegalStateException.class, () -> run(script, message("hi")));
    assertTrue(gateway.actions().isEmpty());
  }

  @Test
  void sandboxHasNoJavaOrHostAccess() throws Exception {
    for (String escape : List.of(
        "Java.type('java.lang.System').exit(1)",
        "Polyglot.eval('js', '1')",
        "load('https://evil/x.js')",
        "print('x')",
        "Packages.java.lang.Runtime.getRuntime()",
        "chat.send.constructor('return host')()",
        "Object.getOwnPropertyNames(globalThis).filter(n => /host/i.test(n)).length ? undefined.x : null; Java.type('x')")) {
      JsCompiledScript script = compile("on.text('go', m => { " + escape + " })");
      assertThrows(RuntimeException.class, () -> run(script, message("go")), escape);
    }
  }

  @Test
  void endlessLoopIsStopped() throws Exception {
    JsCompiledScript script = compile("on.text('loop', m => { while (true) {} })");
    ScriptLimitException e = assertThrows(ScriptLimitException.class,
        () -> run(script, message("loop")));
    assertTrue(e.getMessage().contains("инструкций"));
    assertThrows(ScriptCompileException.class, () -> compile("while(true){}"));
  }

  @Test
  void wallClockTimeoutStopsScript() throws Exception {
    JsScriptEngine strict = new JsScriptEngine(properties(Duration.ofMillis(300), Long.MAX_VALUE));
    try {
      JsCompiledScript script = (JsCompiledScript) strict.compile(
          record("on.text('loop', m => { while (true) {} })"), true);
      long start = System.nanoTime();
      ScriptEvent event = new ScriptEvent(ScriptEvent.Kind.MESSAGE, CHAT,
          new TelegramMessageEntity(message("loop"), null, null));
      assertThrows(ScriptLimitException.class,
          () -> script.run(event, services, record("x"), gateway, null));
      assertTrue(Duration.ofNanos(System.nanoTime() - start).toMillis() < 5000);
    } finally {
      strict.close();
    }
  }

  @Test
  void stringBombIsStopped() throws Exception {
    JsCompiledScript script = compile("on.text('bomb', m => { let s = 'a'; for (let i = 0; i < 40; i++) s += s; m.reply(s.length) })");
    assertThrows(RuntimeException.class, () -> run(script, message("bomb")));
    assertTrue(gateway.actions().isEmpty());
  }

  @Test
  void actionBudgetIsEnforced() throws Exception {
    JsCompiledScript script = compile("on.text('flood', m => { for (let i = 0; i < 100; i++) chat.send('x' + i) })");
    assertThrows(ScriptLimitException.class, () -> run(script, message("flood")));
    assertEquals(10, gateway.actions().size());
  }

  @Test
  void otherChatsRequireAccess() throws Exception {
    JsCompiledScript script = compile("on.text('x', m => bot.chat('-999').send('hi'))");
    assertThrows(SecurityException.class, () -> run(script, message("x")));
    assertTrue(gateway.actions().isEmpty());
  }

  @Test
  void syntaxErrorsPointToLine() {
    ScriptCompileException e = assertThrows(ScriptCompileException.class,
        () -> compile("on.text('a', m => {\n  m.reply('x'\n})"));
    assertTrue(e.getMessage().contains("script.js") || e.getMessage().contains("строка"),
        e.getMessage());
  }

  @Test
  void runtimeErrorsIncludeLogs() throws Exception {
    JsCompiledScript script = compile("on.text('x', m => { log('step 1', {a: 1}); null.boom })");
    RuntimeException e = assertThrows(RuntimeException.class, () -> run(script, message("x")));
    assertTrue(e.getMessage().contains("step 1 {\"a\":1}"), e.getMessage());
  }

  @Test
  void stateDoesNotLeakBetweenRuns() throws Exception {
    JsCompiledScript script = compile("""
        let counter = 0
        on.text('x', m => { counter++; globalThis.leak = (globalThis.leak || 0) + 1; m.reply(counter + ':' + leak) })""");
    run(script, message("x"));
    run(script, message("x"));
    assertEquals(List.of("1:1", "1:1"), gateway.actions().stream()
        .map(RecordingChatGateway.Action::text).toList());
  }

  @Test
  void prefilterSkipsIrrelevantMessages() throws Exception {
    JsCompiledScript script = compile("on.command('x', m => m.reply('y'))");
    ScriptEvent event = new ScriptEvent(ScriptEvent.Kind.MESSAGE, CHAT,
        new TelegramMessageEntity(message("just chatting"), null, null));
    assertFalse(script.mayHandle(event));
  }

  @Test
  void orderFromSetup() throws Exception {
    assertEquals(5, compile("setup({order: 5}); on.text('a', m => 1)").order());
  }

  @Test
  void deletingPeoplesMessagesNeedsAnAdminsScript() throws Exception {
    JsCompiledScript script = compile("on.text(/^(x|y)$/, m => m.text === 'x' ? m.delete() "
        + ": chat.delete(1234))");
    services = new IsolatedScriptServices(null, 10) {
      @Override
      public void checkOwnChatAdmin(String chatId, long ownerId, String source) {
        throw new SecurityException("only admins");
      }
    };
    assertThrows(SecurityException.class, () -> run(script, message("x")));
    assertTrue(gateway.actions().isEmpty());

    ru.holyway.botplatform.storage.memory.MemorySentMessageStore store =
        new ru.holyway.botplatform.storage.memory.MemorySentMessageStore();
    ru.holyway.botplatform.runtime.SentMessages.install(store);
    try {
      store.record(CHAT, 1234, "s1"); // the bot's own message may still be cleaned up
      run(script, message("y"));
      assertEquals("delete", gateway.actions().get(0).type());
    } finally {
      ru.holyway.botplatform.runtime.SentMessages.install(null);
    }
  }

  @Test
  void buttonsCannotImpersonateBotControls() throws Exception {
    for (String data : List.of("bp:D:abc", "script:1")) {
      JsCompiledScript script = compile("on.text('x', m => chat.send('t', {buttons: [[{text: 'ok',"
          + " data: '" + data + "'}]]}))");
      assertThrows(RuntimeException.class, () -> run(script, message("x")), data);
    }
    assertTrue(gateway.actions().isEmpty());
  }

  @Test
  void hugeBuffersAreRefused() throws Exception {
    for (String alloc : List.of("new ArrayBuffer(2e9)", "new Float64Array(5e8)",
        "new Uint8Array({length: 2e9})", "new ArrayBuffer(8, {maxByteLength: 2e9})",
        "new ArrayBuffer(8).constructor(2e9)", "Reflect.construct(Uint8Array, [2e9])")) {
      JsCompiledScript script = compile("on.text('x', m => { " + alloc + "; m.reply('made') })");
      assertThrows(RuntimeException.class, () -> run(script, message("x")), alloc);
    }
    JsCompiledScript small = compile("on.text('x', m => m.reply(String(new Uint8Array(16).length)))");
    run(small, message("x"));
    assertEquals(List.of("16"), gateway.actions().stream()
        .map(RecordingChatGateway.Action::text).toList());
  }
}
