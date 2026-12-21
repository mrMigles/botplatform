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
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "server.address=127.0.0.1",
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
  void catalogPublicationPrivacyAndEditableCopies() throws Exception {
    Cookie cookie = login();
    String source = "on.command('hello', m => m.reply('hello'))";
    String id = runtime.create(GROUP, "js", source, USER, null, "Каталог", "chat").record().id();
    String personal = """
        {"scriptId":"%s","personal":true,"description":"Проверка личной копии"}
        """.formatted(id);
    String shared = personal.replace("true", "false");
    mvc.perform(post("/api/catalog").cookie(cookie).header("X-BP-CSRF", "1")
        .contentType(MediaType.APPLICATION_JSON).content(personal)).andExpect(status().isForbidden());
    when(permissions.isChatAdmin(GROUP, USER)).thenReturn(true);
    mvc.perform(post("/api/catalog").cookie(cookie).header("X-BP-CSRF", "1")
        .contentType(MediaType.APPLICATION_JSON).content(shared)).andExpect(status().isForbidden());
    var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
    String saved = mapper.readTree(mvc.perform(post("/api/catalog").cookie(cookie)
        .header("X-BP-CSRF", "1").contentType(MediaType.APPLICATION_JSON).content(personal))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()).get("id").asText();
    Cookie other = new Cookie(WebAuthService.COOKIE,
        auth.createSession(77, "Друг", java.util.Set.of(GROUP)));
    when(permissions.isBotAdmin(77)).thenReturn(true);
    mvc.perform(get("/api/catalog/" + saved).cookie(other)).andExpect(status().isNotFound());
    mvc.perform(get("/api/catalog").param("q", "личной копии").cookie(other))
        .andExpect(content().json("[]"));
    mvc.perform(delete("/api/catalog/" + saved).cookie(other).header("X-BP-CSRF", "1"))
        .andExpect(status().isNotFound());
    mvc.perform(post("/api/catalog").cookie(other).header("X-BP-CSRF", "1")
        .contentType(MediaType.APPLICATION_JSON).content(shared)).andExpect(status().isForbidden());
    when(permissions.isBotAdmin(USER)).thenReturn(true);
    String path = "/api/catalog/" + mapper.readTree(mvc.perform(post("/api/catalog").cookie(cookie)
        .header("X-BP-CSRF", "1").contentType(MediaType.APPLICATION_JSON).content(shared))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()).get("id").asText();
    String template = """
        {"title":"Версия","description":"Обновлено","source":"%s"}
        """.formatted(source);
    mvc.perform(put(path).cookie(cookie).header("X-BP-CSRF", "1")
        .contentType(MediaType.APPLICATION_JSON).content(template)).andExpect(status().isOk());
    when(permissions.isBotAdmin(USER)).thenReturn(false);
    mvc.perform(put(path).cookie(cookie).header("X-BP-CSRF", "1")
        .contentType(MediaType.APPLICATION_JSON).content(template)).andExpect(status().isForbidden());
    mvc.perform(delete(path).cookie(cookie).header("X-BP-CSRF", "1")).andExpect(status().isForbidden());
    String copy = """
        {"catalogId":"%s","source":"on.command('copy', m => m.reply('copy'))"}
        """.formatted(path.substring(path.lastIndexOf('/') + 1));
    mvc.perform(post("/api/chats/" + GROUP + "/scripts").cookie(cookie).header("X-BP-CSRF", "1")
        .contentType(MediaType.APPLICATION_JSON).content(copy)).andExpect(status().isOk())
        .andExpect(jsonPath("$.ownerId").value(USER)).andExpect(jsonPath("$.source", containsString("copy")))
        .andExpect(jsonPath("$.origin", startsWith("catalog:")));
    mvc.perform(get(path).cookie(cookie)).andExpect(jsonPath("$.source").value(source));
    mvc.perform(delete(path).cookie(other).header("X-BP-CSRF", "1")).andExpect(status().isNoContent());
    mvc.perform(delete("/api/catalog/" + saved).cookie(cookie).header("X-BP-CSRF", "1"))
        .andExpect(status().isNoContent());
  }

  private static String miniData(long issued) throws Exception {
    var utf8 = java.nio.charset.StandardCharsets.UTF_8;
    String user = "{\"id\":77,\"first_name\":\"Анна + К\"}";
    String check = "auth_date=" + issued + "\nchat={}\nsignature=test\nuser=" + user;
    var mac = javax.crypto.Mac.getInstance("HmacSHA256");
    mac.init(new javax.crypto.spec.SecretKeySpec("WebAppData".getBytes(utf8), "HmacSHA256"));
    mac.init(new javax.crypto.spec.SecretKeySpec(mac.doFinal(BOT_TOKEN.getBytes(utf8)), "HmacSHA256"));
    return "user=" + java.net.URLEncoder.encode(user, utf8) + "&auth_date=" + issued
        + "&signature=test&chat=%7B%7D&hash="
        + java.util.HexFormat.of().formatHex(mac.doFinal(check.getBytes(utf8)));
  }

  @Test
  void miniAppFormReachesControllerThroughRealServletFilters(
      @org.springframework.boot.test.web.server.LocalServerPort int port) throws Exception {
    String base = "http://127.0.0.1:" + port;
    var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/mini-login"))
        .header("X-BP-CSRF", "1").header("Origin", base)
        .header("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
        .POST(java.net.http.HttpRequest.BodyPublishers.ofString(
            miniData(java.time.Instant.now().getEpochSecond() - 15))).build();
    try (var client = java.net.http.HttpClient.newHttpClient()) {
      var response = client.send(request, java.net.http.HttpResponse.BodyHandlers.discarding());
      assertEquals(204, response.statusCode());
      assertTrue(response.headers().firstValue("set-cookie").orElseThrow().contains("HttpOnly"));
    }
  }

  @Test
  void miniAppLoginRequiresFreshSignedDataAndHandlesAccountSwitch() throws Exception {
    long now = java.time.Instant.now().getEpochSecond();
    String data = miniData(now);
    var type = "application/x-www-form-urlencoded;charset=UTF-8";
    for (String invalid : java.util.List.of(data.replace("77%2C", "78%2C"),
        data.replace("chat=%7B%7D", "chat=other"), miniData(now - 601), miniData(now + 120))) {
      mvc.perform(post("/mini-login").contentType(type).content(invalid)
          .header("X-BP-CSRF", "1")).andExpect(status().isUnauthorized());
    }
    mvc.perform(post("/mini-login").contentType(type).content(data + "&user=other")
        .header("X-BP-CSRF", "1")).andExpect(status().isForbidden());
    mvc.perform(post("/mini-login").contentType(type).content(data)
        .header("Origin", "https://evil.example").header("X-BP-CSRF", "1"))
        .andExpect(status().isForbidden());
    mvc.perform(post("/mini-login").contentType(type).content(data)).andExpect(status().isForbidden());
    Cookie session = mvc.perform(post("/mini-login").cookie(login()).contentType(type).content(data)
        .header("X-BP-CSRF", "1")).andExpect(status().isNoContent()).andReturn()
        .getResponse().getCookie(WebAuthService.COOKIE);
    mvc.perform(get("/api/me").cookie(session)).andExpect(jsonPath("$.id").value(77))
        .andExpect(jsonPath("$.name").value("Анна + К"));
    mvc.perform(post("/mini-login").contentType(type).content(data)
        .header("X-BP-CSRF", "1")).andExpect(status().isGone());
    mvc.perform(post("/mini-login").cookie(session).contentType(type).content(data)
        .header("X-BP-CSRF", "1")).andExpect(status().isNoContent());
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
  void loginFromAnotherSiteIsRefused() throws Exception {
    String token = auth.issueToken(USER, "Вася", GROUP);
    mvc.perform(post("/auth").param("t", token).header("Origin", "https://evil.example"))
        .andExpect(status().isForbidden());
    mvc.perform(post("/auth").param("t", token).header("Sec-Fetch-Site", "cross-site"))
        .andExpect(status().isForbidden());
    mvc.perform(post("/auth").param("t", token)).andExpect(status().isSeeOther());
  }

  @Test
  void onlyCanonicalChatIdsAreAccepted() throws Exception {
    Cookie cookie = login();
    for (String id : new String[] {"-0100777", "+100777", "-100777 ", "0", "-0"}) {
      mvc.perform(get("/api/chats/{id}/scripts", id).cookie(cookie))
          .andExpect(status().isBadRequest());
    }
    mvc.perform(get("/api/chats/" + GROUP + "/scripts").cookie(cookie))
        .andExpect(status().isOk());
    assertTrue(WebAccess.canonicalChatId("-1001234567890"));
    assertTrue(WebAccess.canonicalChatId("42"));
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
  void longScriptsUseBotAdminBudgetForValidationAndSaving() throws Exception {
    Cookie cookie = login();
    String source = "on.message(m => {}) //" + "x".repeat(25_000);
    String body = "{\"chatId\":\"" + GROUP + "\",\"engine\":\"js\",\"source\":\"" + source + "\"}";
    when(permissions.isChatAdmin(GROUP, USER)).thenReturn(true);
    for (boolean admin : new boolean[]{false, true}) {
      when(permissions.isBotAdmin(USER)).thenReturn(admin);
      mvc.perform(post("/api/validate").cookie(cookie).header("X-BP-CSRF", "1")
              .header("Origin", "http://localhost")
              .contentType(MediaType.APPLICATION_JSON).content(body))
          .andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(admin));
      mvc.perform(post("/api/chats/" + GROUP + "/scripts").cookie(cookie)
              .header("X-BP-CSRF", "1").header("Origin", "http://localhost")
              .contentType(MediaType.APPLICATION_JSON).content(body))
          .andExpect(admin ? status().isOk() : status().isBadRequest());
    }
    assertEquals(1, runtime.list(GROUP).size());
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
    var stale = telegramFields(java.time.Instant.now().minusSeconds(25 * 3600).getEpochSecond());
    mvc.perform(tgLogin(stale)).andExpect(status().isForbidden());
    var hoursOld = telegramFields(java.time.Instant.now().minusSeconds(7200).getEpochSecond());
    mvc.perform(tgLogin(hoursOld)).andExpect(status().isSeeOther());
    // Telegram opened the button without the login data ("Log in as" unticked): explain it
    String page = mvc.perform(get("/tg-login").param("chat", GROUP))
        .andExpect(status().isForbidden()).andReturn().getResponse()
        .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    assertTrue(page.contains("Войти как"), page);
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
  void botAdminsSeeOnlyChatsTheyAreIn() throws Exception {
    when(permissions.isBotAdmin(USER)).thenReturn(true);
    when(permissions.memberStatus(eq("-100888"), anyLong())).thenReturn("left");
    String hidden = runtime.create("-100888", "js", "on.text('h', m => m.reply('h'))", 7, null,
        null, "chat").record().id();
    String otherPrivate = runtime.create("555", "js", "on.text('p', m => m.reply('p'))", 555,
        null, null, "chat").record().id();
    try {
      Cookie cookie = login();
      mvc.perform(get("/api/me").cookie(cookie))
          .andExpect(jsonPath("$.chats[*].id", not(hasItem("-100888"))))
          .andExpect(jsonPath("$.chats[*].id", not(hasItem("555"))));
      mvc.perform(get("/api/chats/-100888/scripts").cookie(cookie))
          .andExpect(status().isForbidden());
      mvc.perform(get("/api/scripts/" + hidden).cookie(cookie)).andExpect(status().isForbidden());
      mvc.perform(get("/api/chats/555/scripts").cookie(cookie)).andExpect(status().isForbidden());
      mvc.perform(get("/api/scripts/" + otherPrivate).cookie(cookie))
          .andExpect(status().isForbidden());
      mvc.perform(delete("/api/scripts/" + hidden).cookie(cookie).header("X-BP-CSRF", "1"))
          .andExpect(status().isForbidden());
    } finally {
      runtime.clear("-100888");
      runtime.clear("555");
    }
  }

  @Test
  void foreignScriptsCanNotBeChangedByMembers() throws Exception {
    Cookie cookie = login();
    String id = runtime.create(GROUP, "js", "on.text('x', m => m.reply('y'))", 7, null, null,
        "chat").record().id();
    // a regular member does not even see other people's scripts
    mvc.perform(get("/api/chats/" + GROUP + "/scripts").cookie(cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(0));
    mvc.perform(get("/api/scripts/" + id).cookie(cookie)).andExpect(status().isForbidden());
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
  void membersSeeOnlyTheirOwnScriptsAdminsSeeTheChat(
      @Autowired ru.holyway.botplatform.storage.ErrorLogStore errorLog) throws Exception {
    Cookie cookie = login();
    String foreign = runtime.create(GROUP, "js", "on.text('a', m => m.reply('a'))", 7, null,
        null, "chat").record().id();
    String legacy = runtime.create(GROUP, "js", "on.text('b', m => m.reply('b'))", 0, null,
        null, "chat").record().id();
    String mine = runtime.create(GROUP, "js", "on.text('c', m => m.reply('c'))", USER, null,
        null, "chat").record().id();
    errorLog.append(new ru.holyway.botplatform.storage.ScriptError(GROUP, foreign, "a",
        "foreign failure", java.time.Instant.now()));
    errorLog.append(new ru.holyway.botplatform.storage.ScriptError(GROUP, mine, "c",
        "my failure", java.time.Instant.now()));

    mvc.perform(get("/api/chats/" + GROUP + "/scripts").cookie(cookie))
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].id").value(mine))
        .andExpect(jsonPath("$[0].canManage").value(true));
    mvc.perform(get("/api/scripts/" + legacy).cookie(cookie)).andExpect(status().isForbidden());
    mvc.perform(get("/api/chats/" + GROUP + "/errors").cookie(cookie))
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].message").value("my failure"));
    mvc.perform(get("/api/me").cookie(cookie))
        .andExpect(jsonPath("$.chats[?(@.id == '" + GROUP + "')].scripts").value(hasItem(1)))
        .andExpect(jsonPath("$.chats[?(@.id == '" + GROUP + "')].admin").value(hasItem(false)));

    when(permissions.isChatAdmin(GROUP, USER)).thenReturn(true);
    mvc.perform(get("/api/chats/" + GROUP + "/scripts").cookie(cookie))
        .andExpect(jsonPath("$.length()").value(3));
    mvc.perform(get("/api/chats/" + GROUP + "/errors").cookie(cookie))
        .andExpect(jsonPath("$.length()").value(2));
  }

  @Test
  void chatSecretsReachTheTestChatOnlyForAdmins(
      @Autowired ru.holyway.botplatform.storage.SecretStore secretStore) throws Exception {
    Cookie cookie = login();
    secretStore.put(GROUP, "TOKEN", "s3cr3t");
    String body = "{\"source\":\"on.text('s', m => m.reply(String(secrets.get('TOKEN'))))\","
        + "\"event\":{\"type\":\"message\",\"text\":\"s\"},\"reset\":true}";
    mvc.perform(post("/api/chats/" + GROUP + "/playground").cookie(cookie)
            .header("X-BP-CSRF", "1").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(jsonPath("$.actions[0].text").value("null"));
    when(permissions.isChatAdmin(GROUP, USER)).thenReturn(true);
    mvc.perform(post("/api/chats/" + GROUP + "/playground").cookie(cookie)
            .header("X-BP-CSRF", "1").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(jsonPath("$.actions[0].text").value("s3cr3t"));
  }

  @Test
  void globalStatsAreForBotAdminsAndHideScriptsAndPeople() throws Exception {
    Cookie cookie = login();
    mvc.perform(get("/api/admin/stats").cookie(cookie)).andExpect(status().isForbidden());
    when(permissions.isBotAdmin(USER)).thenReturn(true);
    when(permissions.memberStatus(eq("-100888"), anyLong())).thenReturn("left");
    runtime.create("-100888", "js", "on.text('secret-code', m => m.reply('x'))", 7, null, null,
        "chat");
    try {
      MvcResult result = mvc.perform(get("/api/admin/stats?period=7d").cookie(cookie))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.period").value("7d"))
          .andExpect(jsonPath("$.scripts.total").isNumber())
          .andExpect(jsonPath("$.system.heapMaxMb").isNumber())
          .andExpect(jsonPath("$.ai.inputTokens").isNumber())
          .andExpect(jsonPath("$.chats[*].label", hasItem(startsWith("Группа #"))))
          .andReturn();
      String body = result.getResponse().getContentAsString();
      assertTrue(!body.contains("secret-code") && !body.contains("-100888")
          && !body.contains("\"userId\"") && !body.contains("ownerId"), body);
    } finally {
      runtime.clear("-100888");
    }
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
