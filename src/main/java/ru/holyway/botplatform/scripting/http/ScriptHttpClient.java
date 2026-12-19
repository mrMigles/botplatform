package ru.holyway.botplatform.scripting.http;

import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.ssl.NoopHostnameVerifier;
import org.apache.hc.client5.http.ssl.SSLConnectionSocketFactoryBuilder;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.client5.http.entity.mime.HttpMultipartMode;
import org.apache.hc.client5.http.entity.mime.MultipartEntityBuilder;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.ssl.SSLContexts;
import org.apache.hc.core5.util.Timeout;
import ru.holyway.botplatform.config.BotProperties;
import ru.holyway.botplatform.scripting.ScriptLimitException;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The only way scripts reach the network. Shared by v1 ({@code request()}) and v2
 * ({@code http.*}). Unlike the legacy RestTemplate it has hard timeouts (a slow endpoint used to
 * block a whole worker partition forever), a response size limit and optional SSRF protection.
 */
public class ScriptHttpClient implements Closeable {

  /** Response: {@code bytes} is the raw body, {@code body} the decoded text (lazy for files). */
  public record HttpResult(int status, String body, Map<String, String> headers, byte[] bytes) {

    public HttpResult(int status, String body, Map<String, String> headers) {
      this(status, body, headers, body == null ? new byte[0]
          : body.getBytes(StandardCharsets.UTF_8));
    }

    public boolean ok() {
      return status >= 200 && status < 300;
    }
  }

  /** A multipart/form-data field: text ({@code value}) or a file ({@code data}). */
  public record Part(String name, String value, byte[] data, String fileName, String contentType) {
  }

  /**
   * One request of a script.
   *
   * @param body     text body or null
   * @param rawBody  binary body (a file) or null; wins over {@code body}
   * @param parts    multipart/form-data fields or null; wins over both bodies
   * @param maxBytes response size limit, 0 for the configured default
   */
  public record Call(String method, String url, Map<String, String> headers, String body,
                     byte[] rawBody, List<Part> parts, long maxBytes) {

    public static Call text(String method, String url, Map<String, String> headers,
                            String body) {
      return new Call(method, url, headers, body, null, null, 0);
    }

    /** Short description for logs and tests. */
    public String describe() {
      return method + " " + url;
    }
  }

  private final CloseableHttpClient client;
  private final long maxResponseBytes;

  public ScriptHttpClient(BotProperties.Http settings) {
    this.maxResponseBytes = settings.maxResponseBytes();
    DnsResolver dns = settings.denyPrivateNetworks()
        ? new PublicOnlyDnsResolver(settings.allowedInternalHosts())
        : SystemDefaultDnsResolver.INSTANCE;
    PoolingHttpClientConnectionManager connections = PoolingHttpClientConnectionManagerBuilder
        .create()
        .setDnsResolver(dns)
        // legacy behaviour kept: many public APIs used by scripts have sloppy certificates
        .setSSLSocketFactory(SSLConnectionSocketFactoryBuilder.create()
            .setSslContext(SSLContexts.createDefault())
            .setHostnameVerifier(NoopHostnameVerifier.INSTANCE)
            .setTlsVersions("TLSv1.2", "TLSv1.3")
            .build())
        .setDefaultConnectionConfig(ConnectionConfig.custom()
            .setConnectTimeout(Timeout.of(settings.connectTimeout()))
            .setSocketTimeout(Timeout.of(settings.readTimeout()))
            .build())
        .setMaxConnTotal(200)
        .setMaxConnPerRoute(20)
        .build();
    this.client = HttpClientBuilder.create()
        .disableCookieManagement()
        .useSystemProperties()
        .setConnectionManager(connections)
        .setDefaultRequestConfig(RequestConfig.custom()
            .setConnectionRequestTimeout(Timeout.of(settings.connectTimeout()))
            .setResponseTimeout(Timeout.of(settings.readTimeout()))
            .build())
        .build();
  }

  /**
   * @param body {@code null} for no body; GET with a body is supported (some scripts need it)
   */
  public HttpResult execute(String method, String url, Map<String, String> headers, String body)
      throws IOException {
    return execute(Call.text(method, url, headers, body));
  }

  public HttpResult execute(Call call) throws IOException {
    String url = call.url();
    URI uri = URI.create(url.trim());
    if (uri.getScheme() == null || !(uri.getScheme().equalsIgnoreCase("http")
        || uri.getScheme().equalsIgnoreCase("https"))) {
      throw new IllegalArgumentException("Поддерживаются только http(s) адреса: " + url);
    }
    HttpUriRequestBase request = new HttpUriRequestBase(call.method().toUpperCase(), uri);
    String contentType = null;
    for (Map.Entry<String, String> header : call.headers().entrySet()) {
      if (header.getValue() == null) {
        continue;
      }
      if (header.getKey().equalsIgnoreCase("Content-Type")) {
        contentType = header.getValue();
      } else {
        request.addHeader(header.getKey(), header.getValue());
      }
    }
    if (call.parts() != null) {
      // the boundary is generated: a Content-Type header of the script would break it
      MultipartEntityBuilder form = MultipartEntityBuilder.create()
          .setContentType(ContentType.create("multipart/form-data"))
          .setMode(HttpMultipartMode.LEGACY)
          .setCharset(StandardCharsets.UTF_8);
      for (Part part : call.parts()) {
        if (part.data() != null) {
          form.addBinaryBody(part.name(), part.data(), part.contentType() == null
              ? ContentType.APPLICATION_OCTET_STREAM : ContentType.parseLenient(part.contentType()),
              part.fileName());
        } else {
          form.addTextBody(part.name(), part.value() == null ? "" : part.value(),
              ContentType.TEXT_PLAIN.withCharset(StandardCharsets.UTF_8));
        }
      }
      request.setEntity(form.build());
    } else if (call.rawBody() != null) {
      request.setEntity(new ByteArrayEntity(call.rawBody(), contentType != null
          ? ContentType.parseLenient(contentType) : ContentType.APPLICATION_OCTET_STREAM));
    } else if (call.body() != null) {
      ContentType type = contentType != null ? ContentType.parseLenient(contentType)
          : ContentType.TEXT_PLAIN.withCharset(StandardCharsets.UTF_8);
      if (type.getCharset() == null) {
        type = type.withCharset(StandardCharsets.UTF_8);
      }
      request.setEntity(new StringEntity(call.body(), type));
    } else if (contentType != null) {
      request.addHeader("Content-Type", contentType);
    }
    long limit = call.maxBytes() > 0 ? call.maxBytes() : maxResponseBytes;
    return client.execute(request, response -> {
      Map<String, String> responseHeaders = new LinkedHashMap<>();
      for (Header h : response.getHeaders()) {
        responseHeaders.merge(h.getName().toLowerCase(), h.getValue(), (a, b) -> a + ", " + b);
      }
      byte[] bytes = read(response.getEntity(), limit);
      // a downloaded file is not decoded: the text is built only if the script asks for it
      String text = call.maxBytes() > 0 ? null : new String(bytes, charset(response.getEntity()));
      return new HttpResult(response.getCode(), text, responseHeaders, bytes);
    });
  }

  private static Charset charset(HttpEntity entity) {
    if (entity == null) {
      return StandardCharsets.UTF_8;
    }
    ContentType type = ContentType.parseLenient(entity.getContentType());
    return type != null && type.getCharset() != null ? type.getCharset() : StandardCharsets.UTF_8;
  }

  private static byte[] read(HttpEntity entity, long limit) throws IOException {
    if (entity == null) {
      return new byte[0];
    }
    try (InputStream in = entity.getContent()) {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buffer = new byte[8192];
      int read;
      while ((read = in.read(buffer)) != -1) {
        if (out.size() + read > limit) {
          throw new ScriptLimitException("Ответ сервера больше " + limit + " байт");
        }
        out.write(buffer, 0, read);
      }
      return out.toByteArray();
    }
  }

  @Override
  public void close() throws IOException {
    client.close();
  }

  /** Resolves names but refuses loopback, private, link-local and other internal addresses. */
  static final class PublicOnlyDnsResolver implements DnsResolver {

    private final java.util.Set<String> allowedInternal;

    PublicOnlyDnsResolver() {
      this(List.of());
    }

    PublicOnlyDnsResolver(List<String> allowedInternal) {
      this.allowedInternal = allowedInternal == null ? java.util.Set.of()
          : allowedInternal.stream().map(h -> h.strip().toLowerCase(java.util.Locale.ROOT))
              .filter(h -> !h.isEmpty()).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
      InetAddress[] all = SystemDefaultDnsResolver.INSTANCE.resolve(host);
      if (allowedInternal.contains(host.toLowerCase(java.util.Locale.ROOT))) {
        return all; // explicitly allowed internal service (exact name, no IP literals)
      }
      InetAddress[] allowed = Arrays.stream(all).filter(a -> !isInternal(a))
          .toArray(InetAddress[]::new);
      if (allowed.length == 0) {
        throw new UnknownHostException("Запросы во внутреннюю сеть запрещены: " + host);
      }
      return allowed;
    }

    @Override
    public String resolveCanonicalHostname(String host) throws UnknownHostException {
      return SystemDefaultDnsResolver.INSTANCE.resolveCanonicalHostname(host);
    }

    static boolean isInternal(InetAddress a) {
      if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress()
          || a.isSiteLocalAddress() || a.isMulticastAddress()) {
        return true;
      }
      byte[] b = a.getAddress();
      if (a instanceof Inet6Address) {
        return (b[0] & 0xfe) == 0xfc // unique local fc00::/7
            || (b[0] == 0x00 && b[1] == 0x64 && (b[2] & 0xff) == 0xff && (b[3] & 0xff) == 0x9b); // NAT64
      }
      int first = b[0] & 0xff;
      int second = b[1] & 0xff;
      return first == 0 || (first == 100 && second >= 64 && second <= 127) // CGNAT
          || (first == 169 && second == 254)
          || (first == 198 && (second == 18 || second == 19)) // benchmarking
          || first >= 224; // multicast and reserved
    }
  }

  public static List<String> supportedMethods() {
    return List.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD");
  }
}
