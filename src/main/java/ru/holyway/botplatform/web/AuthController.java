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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.holyway.botplatform.telegram.ui.Html;

import java.time.Duration;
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

  public AuthController(WebAuthService auth, WebSettings settings) {
    this.auth = auth;
    this.devLogin = settings.devLogin();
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
  public record WebSettings(boolean devLogin) {
  }

  private static String page(String title, String text, String token) {
    String form = token == null ? "" : "<form method=\"post\" action=\"/auth\">"
        + "<input type=\"hidden\" name=\"t\" value=\"" + Html.escape(token).replace("\"", "&quot;")
        + "\"><button class=\"btn btn-primary btn-wide\" type=\"submit\">Войти</button></form>";
    return "<!DOCTYPE html><html lang=\"ru\"><head><meta charset=\"utf-8\">"
        + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
        + "<meta name=\"referrer\" content=\"no-referrer\">"
        + "<title>" + Html.escape(title) + "</title><link rel=\"stylesheet\" href=\"/app.css\">"
        + "</head><body class=\"auth-page\"><main class=\"auth-card\">"
        + "<div class=\"logo\">⚡</div><h1>" + Html.escape(title) + "</h1><p>" + text + "</p>"
        + form + "</main></body></html>";
  }
}
