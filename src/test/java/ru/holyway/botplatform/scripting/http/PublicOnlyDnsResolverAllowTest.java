package ru.holyway.botplatform.scripting.http;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import ru.holyway.botplatform.config.BotProperties;

import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PublicOnlyDnsResolverAllowTest {

  @Test
  void onlyNamedInternalHostsAreAllowed() throws Exception {
    ScriptHttpClient.PublicOnlyDnsResolver resolver =
        new ScriptHttpClient.PublicOnlyDnsResolver(List.of("localhost"));
    assertTrue(resolver.resolve("LOCALHOST").length > 0);
    assertThrows(UnknownHostException.class, () -> resolver.resolve("127.0.0.1"));
    assertThrows(UnknownHostException.class,
        () -> new ScriptHttpClient.PublicOnlyDnsResolver().resolve("localhost"));
  }

  @Test
  void realClientRefusesInternalAddressesIncludingIpLiterals() throws Exception {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", exchange -> {
      byte[] body = "secret".getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(200, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    server.start();
    int port = server.getAddress().getPort();
    try (ScriptHttpClient denied = new ScriptHttpClient(new BotProperties.Http(
            Duration.ofSeconds(2), Duration.ofSeconds(2), 1000, true, List.of()));
         ScriptHttpClient allowed = new ScriptHttpClient(new BotProperties.Http(
            Duration.ofSeconds(2), Duration.ofSeconds(2), 1000, true, List.of("localhost")))) {
      for (String url : new String[]{"http://127.0.0.1:" + port + "/", "http://localhost:" + port
          + "/", "http://[::ffff:127.0.0.1]:" + port + "/", "http://2130706433:" + port + "/"}) {
        assertThrows(Exception.class, () -> denied.execute("GET", url, Map.of(), null), url);
      }
      assertThrows(Exception.class, () -> allowed.execute("GET", "http://127.0.0.1:" + port
          + "/", Map.of(), null));
      assertEquals("secret", allowed.execute("GET", "http://localhost:" + port + "/", Map.of(),
          null).body());
    } finally {
      server.stop(0);
    }
  }
}
