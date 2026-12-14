package ru.holyway.botplatform.web;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import ru.holyway.botplatform.runtime.PermissionService;
import ru.holyway.botplatform.runtime.ScriptRuntime;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
    "bot.storage=memory",
    "bot.web.public-url=http://localhost",
    "bot.telegram.username=",
    "bot.telegram.token=" + WebApiIntegrationTest.BOT_TOKEN,
    "management.health.mongo.enabled=false"})
@AutoConfigureMockMvc
class WebApiIntegrationTest {

  static final String BOT_TOKEN = "123456:TEST-TOKEN";
  static final String GROUP = "-100777";
  static final long USER = 42;

  @Autowired
  MockMvc mvc;
  @Autowired
  WebAuthService auth;
  @Autowired
  ScriptRuntime runtime;
  @MockitoBean
  PermissionService permissions;

  @BeforeEach
  void setUp() {
    when(permissions.memberStatus(anyString(), anyLong())).thenReturn("member");
    when(permissions.isChatAdmin(anyString(), anyLong())).thenReturn(false);
    when(permissions.isBotAdmin(anyLong())).thenReturn(false);
    runtime.clear(GROUP);
  }

  Cookie login() throws Exception {
    String token = auth.issueToken(USER, "Вася", GROUP);
    MvcResult result = mvc.perform(post("/auth").param("t", token))
        .andExpect(status().isSeeOther())
        .andExpect(header().string("Location", "/#chat=" + GROUP))
        .andReturn();
    Cookie cookie = result.getResponse().getCookie(WebAuthService.COOKIE);
    assertNotNull(cookie);
    return cookie;
  }

  @Test
  void apiRequiresSession() throws Exception {
    mvc.perform(get("/api/me")).andExpect(status().isUnauthorized());
    mvc.perform(get("/api/me").cookie(new Cookie(WebAuthService.COOKIE, "forged")))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void loginTokenIsOneTimeAndGetDoesNotConsumeIt() throws Exception {
    String token = auth.issueToken(USER, "Вася", GROUP);
    mvc.perform(get("/auth").param("t", token)).andExpect(status().isOk())
        .andExpect(content().string(containsString("Войти")));
    mvc.perform(get("/auth").param("t", token)).andExpect(status().isOk());
    MvcResult first = mvc.perform(post("/auth").param("t", token))
        .andExpect(status().isSeeOther()).andReturn();
    String setCookie = first.getResponse().getHeader("Set-Cookie");
    assertTrue(setCookie.contains("HttpOnly"), setCookie);
    assertTrue(setCookie.contains("SameSite=Lax"), setCookie);
    assertTrue(setCookie.contains("Max-Age=2592000"), setCookie);
    mvc.perform(post("/auth").param("t", token)).andExpect(status().isGone());
    mvc.perform(post("/auth").param("t", "garbage")).andExpect(status().isGone());
  }

  @Test
  void meListsGrantedChats() throws Exception {
    Cookie cookie = login();
    mvc.perform(get("/api/me").cookie(cookie)).andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(USER))
        .andExpect(jsonPath("$.chats[*].id", hasItem(GROUP)));
  }

  @Test
  void securityHeadersArePresent() throws Exception {
    mvc.perform(get("/auth")).andExpect(header().string("Content-Security-Policy",
            containsString("script-src 'self'")))
        .andExpect(header().string("X-Frame-Options", "DENY"))
        .andExpect(header().string("Referrer-Policy", "no-referrer"));
  }

  @Test
  void mutationsNeedCsrfHeaderAndSameOrigin() throws Exception {
    Cookie cookie = login();
    String body = "{\"engine\":\"js\",\"source\":\"on.text('a', m => m.reply('b'))\"}";
    mvc.perform(post("/api/chats/" + GROUP + "/scripts").cookie(cookie)
            .contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isForbidden());
    mvc.perform(post("/api/chats/" + GROUP + "/scripts").cookie(cookie)
            .header("X-BP-CSRF", "1").header("Origin", "https://evil.example")
            .contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isForbidden());
    mvc.perform(post("/api/chats/" + GROUP + "/scripts").cookie(cookie)
            .header("X-BP-CSRF", "1").header("Origin", "http://localhost")
            .contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.ownerId").value(USER))
        .andExpect(jsonPath("$.canManage").value(true));
    assertEquals(1, runtime.list(GROUP).size());
  }

  java.util.Map<String, String> telegramFields(long authDate) {
    java.util.Map<String, String> fields = new java.util.LinkedHashMap<>();
    fields.put("id", String.valueOf(USER));
    fields.put("first_name", "Вася");
    fields.put("username", "vasya");
    fields.put("auth_date", String.valueOf(authDate));
    fields.put("hash", TelegramLoginVerifier.sign(BOT_TOKEN, fields));
    return fields;
  }

  org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder tgLogin(
      java.util.Map<String, String> fields) {
    var request = get("/tg-login").param("chat", GROUP).param("script", "abc123");
    fields.forEach(request::param);
    return request;
  }

  @Test
  void telegramLoginButtonSignsInAndOpensTheScript() throws Exception {
    var fields = telegramFields(java.time.Instant.now().getEpochSecond());
    MvcResult result = mvc.perform(tgLogin(fields))
        .andExpect(status().isSeeOther())
        .andExpect(header().string("Location", "/#chat=" + GROUP + "&script=abc123"))
        .andReturn();
    Cookie cookie = result.getResponse().getCookie(WebAuthService.COOKIE);
    assertNotNull(cookie);
    assertTrue(cookie.isHttpOnly());
    mvc.perform(get("/api/me").cookie(cookie)).andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(USER));
    // the same signed URL again: fine in the browser that is already signed in ...
    mvc.perform(tgLogin(fields).cookie(cookie)).andExpect(status().isSeeOther());
    // ... but useless anywhere else
    mvc.perform(tgLogin(fields)).andExpect(status().isGone());
  }

  @Test
  void forgedOrStaleTelegramLoginIsRejected() throws Exception {
    var forged = telegramFields(java.time.Instant.now().getEpochSecond());
    forged.put("id", "1"); // signed for USER, claims another user
    mvc.perform(tgLogin(forged)).andExpect(status().isForbidden())
        .andExpect(header().doesNotExist("Set-Cookie"));
    var stale = telegramFields(java.time.Instant.now().minusSeconds(7200).getEpochSecond());
    mvc.perform(tgLogin(stale)).andExpect(status().isForbidden());
    mvc.perform(get("/tg-login").param("chat", GROUP)).andExpect(status().isForbidden());
  }

  @Test
  void oneTimeLinkPageSubmitsItself() throws Exception {
    String token = auth.issueToken(USER, "Вася", GROUP);
    mvc.perform(get("/auth").param("t", token)).andExpect(status().isOk())
        .andExpect(content().string(containsString("/auth.js")));
  }

  @Test
  void membershipNotTheLoginChatDecidesAccess() throws Exception {
    Cookie cookie = login();
    // a member of another group sees it without a new login link
    mvc.perform(get("/api/chats/-100999/scripts").cookie(cookie))
        .andExpect(status().isOk());
    when(permissions.memberStatus(eq("-100999"), anyLong())).thenReturn("left");
    mvc.perform(get("/api/chats/-100999/scripts").cookie(cookie))
        .andExpect(status().isForbidden());
    // private chats of other people are never visible to non-admins
    mvc.perform(get("/api/chats/555/scripts").cookie(cookie))
        .andExpect(status().isForbidden());
    when(permissions.memberStatus(eq(GROUP), anyLong())).thenReturn("left");
    mvc.perform(get("/api/chats/" + GROUP + "/scripts").cookie(cookie))
        .andExpect(status().isForbidden());
  }

  @Test
  void foreignScriptsCanNotBeChangedByMembers() throws Exception {
    Cookie cookie = login();
    String id = runtime.create(GROUP, "js", "on.text('x', m => m.reply('y'))", 7, null, null,
        "chat").record().id();
    mvc.perform(get("/api/chats/" + GROUP + "/scripts").cookie(cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].canManage").value(false));
    mvc.perform(delete("/api/scripts/" + id).cookie(cookie).header("X-BP-CSRF", "1"))
        .andExpect(status().isForbidden());
    when(permissions.isChatAdmin(GROUP, USER)).thenReturn(true);
    mvc.perform(delete("/api/scripts/" + id).cookie(cookie).header("X-BP-CSRF", "1"))
        .andExpect(status().isNoContent());
  }

  @Test
  void updateRenamesAndReplacesSource() throws Exception {
    Cookie cookie = login();
    String id = runtime.create(GROUP, "js", "on.text('x', m => m.reply('y'))", USER, null, null,
        "chat").record().id();
    mvc.perform(put("/api/scripts/" + id).cookie(cookie).header("X-BP-CSRF", "1")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"source\":\"on.text('x', m => m.reply('z'))\",\"name\":\"Новое\",\"feature\":\"Фича\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.name").value("Новое"))
        .andExpect(jsonPath("$.feature").value("Фича"))
        .andExpect(jsonPath("$.source").value("on.text('x', m => m.reply('z'))"));
    mvc.perform(post("/api/scripts/" + id + "/enabled").cookie(cookie).header("X-BP-CSRF", "1")
            .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("disabled"));
  }

  @Test
  void validateReportsErrorLine() throws Exception {
    Cookie cookie = login();
    mvc.perform(post("/api/validate").cookie(cookie).header("X-BP-CSRF", "1")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"chatId\":\"" + GROUP + "\",\"engine\":\"js\",\"source\":\"on.text('a', m => {\\n  m.reply(\\n})\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.ok").value(false))
        .andExpect(jsonPath("$.line").isNumber());
    mvc.perform(post("/api/validate").cookie(cookie).header("X-BP-CSRF", "1")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"chatId\":\"" + GROUP + "\",\"engine\":\"groovy\",\"source\":\"script().when(any()).then(sout(\\\"x\\\".execute()))\"}"))
        .andExpect(jsonPath("$.ok").value(false))
        .andExpect(jsonPath("$.error", containsString("execute")));
  }

  @Test
  void playgroundRunsWithoutSaving() throws Exception {
    Cookie cookie = login();
    mvc.perform(post("/api/chats/" + GROUP + "/playground").cookie(cookie)
            .header("X-BP-CSRF", "1").contentType(MediaType.APPLICATION_JSON)
            .content("{\"source\":\"on.command('hi', m => { store.incr('n'); m.reply('hello ' + m.args) })\","
                + "\"event\":{\"type\":\"message\",\"text\":\"/hi world\"}}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.handled").value(true))
        .andExpect(jsonPath("$.actions[0].text").value("hello world"))
        .andExpect(jsonPath("$.store.n").value(1));
    assertTrue(runtime.list(GROUP).isEmpty());
  }

  @Test
  void examplesAndDocsAreServed() throws Exception {
    Cookie cookie = login();
    mvc.perform(get("/api/examples").cookie(cookie)).andExpect(status().isOk())
        .andExpect(jsonPath("$[0].source").isString());
    mvc.perform(get("/api/docs").cookie(cookie)).andExpect(status().isOk())
        .andExpect(jsonPath("$.js", containsString("Триггеры")));
  }

  @Test
  void logoutRevokesSession() throws Exception {
    Cookie cookie = login();
    mvc.perform(post("/api/logout").cookie(cookie).header("X-BP-CSRF", "1"))
        .andExpect(status().isNoContent());
    mvc.perform(get("/api/me").cookie(cookie)).andExpect(status().isUnauthorized());
  }

  @Test
  void devLoginIsDisabledByDefault() throws Exception {
    mvc.perform(get("/dev-login")).andExpect(status().isNotFound());
  }
}
