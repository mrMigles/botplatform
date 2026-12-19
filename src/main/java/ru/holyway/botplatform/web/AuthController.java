package ru.holyway.botplatform.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.holyway.botplatform.telegram.ui.Html;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Login pages. GET only shows a confirmation page, the token is consumed by the POST: link
 * previews and prefetchers never burn a login link.
 */
@RestController
public class AuthController {

  private final WebAuthService auth;
  private final boolean devLogin;
  private final TelegramLoginVerifier telegram;
  private final String botUsername;
  /** Signatures already exchanged for a session: a login URL works once. */
  private final Cache<String, Boolean> usedSignatures = Caffeine.newBuilder()
      .expireAfterWrite(Duration.ofHours(25)).maximumSize(100_000).build();

  public AuthController(WebAuthService auth, WebSettings settings,
                        TelegramLoginVerifier telegram) {
    this.auth = auth;
    this.devLogin = settings.devLogin();
    this.botUsername = settings.botUsername();
    this.telegram = telegram;
  }

  /**
   * Target of the "🛠 Редактор" login buttons: Telegram appends the signed user data, so the
   * tap opens the editor signed in, on the requested chat and script.
   */
  @GetMapping(value = "/tg-login", produces = MediaType.TEXT_HTML_VALUE)
  public ResponseEntity<String> telegramLogin(@RequestParam Map<String, String> params,
                                              HttpServletRequest request) {
    String chat = params.get("chat");
    String script = params.get("script");
    String redirect = chat == null ? null : "chat=" + chat + (script == null ? "" : "&script=" + script);
    String current = WebSecurityFilter.cookie(request, WebAuthService.COOKIE);
    Optional<TelegramLoginVerifier.TelegramUser> user = telegram.verify(params, Instant.now());
    if (user.isEmpty()) {
      String start = startLink(chat, script);
      String hint = params.containsKey("hash") ? "Кнопка устарела или данные Telegram не прошли "
          + "проверку." : "Telegram открыл ссылку без входа — в окне подтверждения должна стоять "
          + "галочка «Войти как …».";
      return ResponseEntity.status(HttpStatus.FORBIDDEN).contentType(MediaType.TEXT_HTML)
          .body(page("Вход не подтверждён", hint + (start == null
              ? " Нажмите «🛠 Редактор» в чате ещё раз." : " Можно войти и без этого: бот "
              + "пришлёт одноразовую ссылку в личные сообщения."), null, start == null ? null
              : new String[] {"🔐 Войти через личку с ботом", start}));
    }
    long userId = user.get().id();
    boolean reused = usedSignatures.asMap().putIfAbsent(params.get("hash"), true) != null;
    if (reused && auth.resolve(current).map(s -> s.userId() != userId).orElse(true)) {
      return ResponseEntity.status(HttpStatus.GONE).contentType(MediaType.TEXT_HTML)
          .body(page("Ссылка уже использована", "Нажмите «🛠 Редактор» в чате ещё раз.", null));
    }
    String name = user.get().firstName() != null ? user.get().firstName()
        : user.get().username() != null ? user.get().username() : String.valueOf(userId);
    String chatId = chat != null && chat.matches("-?\\d{1,20}") ? chat : null;
    String session = auth.loginTelegram(userId, name, chatId, current);
    return ResponseEntity.status(HttpStatus.SEE_OTHER)
        .header(HttpHeaders.SET_COOKIE, cookie(session, auth.sessionTtl(), request))
        .header(HttpHeaders.LOCATION, location(redirect)).build();
  }

  @PostMapping(value = "/mini-login", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
  public ResponseEntity<Void> miniLogin(HttpServletRequest request,
      @RequestBody MultiValueMap<String, String> fields) {
    if (!auth.configured() || request.getHeader(WebSecurityFilter.CSRF_HEADER) == null
        || !WebSecurityFilter.sameOrigin(request)
        || "cross-site".equals(request.getHeader("Sec-Fetch-Site"))
        || fields.values().stream().anyMatch(values -> values.size() != 1 || values.getFirst() == null)) {
      return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
    }
    var user = telegram.verifyMiniApp(fields.toSingleValueMap(), Instant.now()).orElse(null);
    if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
    String current = WebSecurityFilter.cookie(request, WebAuthService.COOKIE);
    boolean reused = usedSignatures.asMap().putIfAbsent(fields.getFirst("hash"), true) != null;
    if (reused && auth.resolve(current).map(s -> s.userId() != user.id()).orElse(true)) {
      return ResponseEntity.status(HttpStatus.GONE).build();
    }
    String name = user.firstName() == null ? String.valueOf(user.id()) : user.firstName();
    String session = auth.loginTelegram(user.id(), name, String.valueOf(user.id()), current);
    return ResponseEntity.noContent().header(HttpHeaders.CACHE_CONTROL, "no-store")
        .header(HttpHeaders.SET_COOKIE, cookie(session, auth.sessionTtl(), request)).build();
  }

  @GetMapping(value = "/auth", produces = MediaType.TEXT_HTML_VALUE)
  public String confirm(@RequestParam(value = "t", required = false) String token) {
    if (token == null || token.isBlank()) {
      return page("Нужна ссылка из чата", "Отправьте боту команду <b>/web</b> — он пришлёт "
          + "одноразовую ссылку для входа.", null);
    }
    return page("Редактор скриптов", "Вы входите в веб-редактор скриптов бота. Ссылка "
        + "одноразовая и действует 10 минут.", token);
  }

  @PostMapping(value = "/auth", produces = MediaType.TEXT_HTML_VALUE)
  public ResponseEntity<String> login(@RequestParam("t") String token,
                                      HttpServletRequest request) {
    if (!WebSecurityFilter.sameOrigin(request)
        || "cross-site".equals(request.getHeader("Sec-Fetch-Site"))) {
      // another site must not sign the browser into someone else's account (login CSRF)
      return ResponseEntity.status(HttpStatus.FORBIDDEN).contentType(MediaType.TEXT_HTML)
          .body(page("Вход отклонён", "Откройте ссылку для входа заново.", null));
    }
    String current = WebSecurityFilter.cookie(request, WebAuthService.COOKIE);
    Optional<WebAuthService.Login> session = auth.login(token, current);
    if (session.isEmpty()) {
      return ResponseEntity.status(HttpStatus.GONE).contentType(MediaType.TEXT_HTML)
          .body(page("Ссылка устарела", "Ссылка уже использована или её срок истёк. Отправьте "
              + "<b>/web</b> в чат ещё раз.", null));
    }
    return ResponseEntity.status(HttpStatus.SEE_OTHER)
        .header(HttpHeaders.SET_COOKIE, cookie(session.get().session(), auth.sessionTtl(), request))
        .header(HttpHeaders.LOCATION, location(session.get().redirect())).build();
  }

  /** Only our own fragment format is accepted: no open redirect. */
  static String location(String redirect) {
    if (redirect != null && redirect.matches("chat=-?\\d{1,20}(&script=[A-Za-z0-9]{1,20})?")) {
      return "/#" + redirect;
    }
    return "/";
  }

  @PostMapping("/api/logout")
  public ResponseEntity<Void> logout(HttpServletRequest request) {
    auth.logout(WebSecurityFilter.cookie(request, WebAuthService.COOKIE));
    return ResponseEntity.noContent()
        .header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO, request)).build();
  }

  /** Local development helper, refused unless BOT_WEB_DEV_LOGIN=true with memory storage. */
  @GetMapping("/dev-login")
  public ResponseEntity<Void> devLogin(HttpServletRequest request, HttpServletResponse response) {
    if (!devLogin) {
      return ResponseEntity.notFound().build();
    }
    String session = auth.createSession(1, "Разработчик", Set.of("1", "-1001"));
    return ResponseEntity.status(HttpStatus.SEE_OTHER)
        .header(HttpHeaders.SET_COOKIE, cookie(session, auth.sessionTtl(), request))
        .header(HttpHeaders.LOCATION, "/").build();
  }

  static String cookie(String value, Duration ttl, HttpServletRequest request) {
    boolean https = request.isSecure()
        || "https".equalsIgnoreCase(request.getHeader("X-Forwarded-Proto"));
    return ResponseCookie.from(WebAuthService.COOKIE, value).httpOnly(true).secure(https)
        .sameSite("Lax").path("/").maxAge(ttl).build().toString();
  }

  /** Settings needed here, kept small to avoid depending on the whole properties tree. */
  public record WebSettings(boolean devLogin, String botUsername) {
  }

  /** Deep link into the private chat: /start web_&lt;chat&gt;[_&lt;script&gt;] sends a one-time link. */
  private String startLink(String chat, String script) {
    if (botUsername == null || botUsername.isBlank() || !botUsername.matches("\\w{3,64}")) {
      return null;
    }
    String param = "web";
    if (chat != null && chat.matches("-?\\d{1,20}")) {
      param += "_" + chat;
      if (script != null && script.matches("[A-Za-z0-9]{1,20}")) {
        param += "_" + script;
      }
    }
    return "https://t.me/" + botUsername + "?start=" + param;
  }

  private static String page(String title, String text, String token) {
    return page(title, text, token, null);
  }

  private static String page(String title, String text, String token, String[] link) {
    String form = token == null ? "" : "<form method=\"post\" action=\"/auth\">"
        + "<input type=\"hidden\" name=\"t\" value=\"" + Html.escape(token).replace("\"", "&quot;")
        + "\"><button class=\"btn btn-primary btn-wide\" type=\"submit\">Войти</button></form>";
    return "<!DOCTYPE html><html lang=\"ru\"><head><meta charset=\"utf-8\">"
        + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
        + "<meta name=\"referrer\" content=\"no-referrer\">"
        + "<title>" + Html.escape(title) + "</title><link rel=\"stylesheet\" href=\"/app.css\">"
        + "</head><body class=\"auth-page\"><main class=\"auth-card\">"
        + "<div class=\"logo\">⚡</div><h1>" + Html.escape(title) + "</h1><p>" + text + "</p>"
        + form + (link == null ? "" : "<a class=\"btn btn-primary btn-wide\" href=\""
        + Html.escape(link[1]).replace("\"", "&quot;") + "\">" + Html.escape(link[0]) + "</a>")
        + "</main>" + (token == null ? "" : "<script src=\"/auth.js\"></script>")
        + "</body></html>";
  }
}
