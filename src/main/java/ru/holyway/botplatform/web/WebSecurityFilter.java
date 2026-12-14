package ru.holyway.botplatform.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URI;
import java.util.Arrays;
import java.util.Optional;
import java.util.Set;

/**
 * Security for the web editor:
 * <ul>
 *   <li>/api/** needs a valid session cookie (401 otherwise);</li>
 *   <li>state changing API calls need the custom {@code X-BP-CSRF} header (cross site forms can
 *   not set it) and, when the browser sends one, an Origin matching the host;</li>
 *   <li>every response gets strict security headers: CSP without inline scripts or third party
 *   origins, no framing, no referrer (login links contain a token).</li>
 * </ul>
 */
public class WebSecurityFilter extends OncePerRequestFilter {

  static final String CSRF_HEADER = "X-BP-CSRF";
  private static final Set<String> SAFE = Set.of("GET", "HEAD", "OPTIONS");

  private final WebAuthService auth;

  public WebSecurityFilter(WebAuthService auth) {
    this.auth = auth;
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                  FilterChain chain) throws ServletException, IOException {
    response.setHeader("Content-Security-Policy", "default-src 'self'; img-src 'self' data:; "
        + "style-src 'self'; script-src 'self'; connect-src 'self'; frame-ancestors 'none'; "
        + "base-uri 'none'; form-action 'self'");
    response.setHeader("X-Content-Type-Options", "nosniff");
    response.setHeader("X-Frame-Options", "DENY");
    response.setHeader("Referrer-Policy", "no-referrer");
    response.setHeader("Permissions-Policy", "camera=(), microphone=(), geolocation=()");
    // the raw URI may carry ";params", "//" or encoded characters; protect anything that maps
    // or might map to the API
    String path = request.getRequestURI();
    String servletPath = request.getServletPath() + (request.getPathInfo() == null ? ""
        : request.getPathInfo());
    if (!path.startsWith("/api/") && !servletPath.startsWith("/api")
        && !path.toLowerCase(java.util.Locale.ROOT).contains("api")) {
      chain.doFilter(request, response);
      return;
    }
    response.setHeader("Cache-Control", "no-store");
    if (!SAFE.contains(request.getMethod())) {
      if (request.getHeader(CSRF_HEADER) == null || !sameOrigin(request)) {
        response.sendError(HttpServletResponse.SC_FORBIDDEN, "CSRF check failed");
        return;
      }
    }
    Optional<WebUser> user = auth.resolve(cookie(request, WebAuthService.COOKIE)).map(WebUser::new);
    if (user.isEmpty()) {
      response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
      response.setContentType("application/json");
      response.getWriter().write("{\"error\":\"unauthorized\"}");
      return;
    }
    request.setAttribute(WebUser.ATTRIBUTE, user.get());
    chain.doFilter(request, response);
  }

  static boolean sameOrigin(HttpServletRequest request) {
    String origin = request.getHeader("Origin");
    if (origin == null || origin.equals("null")) {
      return origin == null;
    }
    String host = request.getHeader("X-Forwarded-Host");
    if (host == null) {
      host = request.getHeader("Host");
    }
    if (host == null) {
      host = request.getServerName() + ":" + request.getServerPort();
    }
    try {
      URI uri = URI.create(origin);
      return normalize(host).equalsIgnoreCase(normalize(uri.getHost() + (uri.getPort() > 0
          ? ":" + uri.getPort() : "")));
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  /** host[:port] without the default http/https ports. */
  static String normalize(String hostPort) {
    return hostPort.replaceFirst(":(80|443)$", "");
  }

  static String cookie(HttpServletRequest request, String name) {
    Cookie[] cookies = request.getCookies();
    if (cookies == null) {
      return null;
    }
    return Arrays.stream(cookies).filter(c -> name.equals(c.getName())).map(Cookie::getValue)
        .findFirst().orElse(null);
  }
}
