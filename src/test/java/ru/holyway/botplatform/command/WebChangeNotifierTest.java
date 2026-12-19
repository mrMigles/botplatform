package ru.holyway.botplatform.command;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import ru.holyway.botplatform.runtime.RuntimeTestSupport;
import ru.holyway.botplatform.runtime.ScriptRuntime.LoadedScript;
import ru.holyway.botplatform.scripting.engine.groovy.GroovyDslEngine;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngine;
import ru.holyway.botplatform.storage.WebAuthStore;
import ru.holyway.botplatform.web.WebChangeNotifierAccess;
import ru.holyway.botplatform.web.WebUser;

import java.time.Instant;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static ru.holyway.botplatform.runtime.RuntimeTestSupport.CHAT;

class WebChangeNotifierTest {

  static final GroovyDslEngine GROOVY = new GroovyDslEngine();
  static final JsScriptEngine JS = new JsScriptEngine(RuntimeTestSupport.properties(100, 20000));

  @AfterAll
  static void close() {
    JS.close();
  }

  static WebUser user(long id, String name) {
    return new WebUser(new WebAuthStore.Session("h", id, name, Set.of(), Instant.now(),
        Instant.now().plusSeconds(60)));
  }

  @Test
  void webChangesAreAnnouncedInTheChatWithTheirAuthor() throws Exception {
    CommandHarness h = new CommandHarness(GROOVY, JS);
    WebChangeNotifierAccess notifier = new WebChangeNotifierAccess(() -> h.sender, h.views);
    LoadedScript s = h.runtime.create(CHAT, "js", "on.text('a', m => m.reply('b'))",
        CommandHarness.OWNER, null, null, "web");
    WebUser author = user(CommandHarness.OWNER, "<Ann>");

    notifier.created(author, s);
    ArgumentCaptor<SendMessage> sent = ArgumentCaptor.forClass(SendMessage.class);
    verify(h.sender, timeout(3000)).execute(sent.capture());
    String text = sent.getValue().getText();
    assertTrue(text.contains("tg://user?id=" + CommandHarness.OWNER) && text.contains("&lt;Ann&gt;")
        && text.contains("новый скрипт") && text.contains("#" + s.record().id()), text);

    notifier.edited(author, s); // quick re-save: same message is updated, no new one
    verify(h.sender, timeout(3000)).execute(any(EditMessageText.class));
    notifier.deleted(author, s);
    verify(h.sender, timeout(3000).times(2)).execute(sent.capture());
    assertTrue(sent.getValue().getText().contains("/trash"));
    assertTrue(CommandHarness.callbackData(sent.getValue().getReplyMarkup())
        .contains("bp:restore:" + s.record().id()));
    verify(h.sender, times(1)).execute(any(EditMessageText.class));

    // the author's own private chat: nobody else to tell
    LoadedScript own = h.runtime.create(String.valueOf(CommandHarness.OWNER), "js",
        "on.text('a', m => m.reply('b'))", CommandHarness.OWNER, null, null, "web");
    notifier.created(author, own);
    Thread.sleep(300);
    verify(h.sender, times(2)).execute(any(SendMessage.class));
    verify(h.sender, never()).execute(any(org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage.class));
  }
}
