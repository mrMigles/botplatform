package ru.holyway.botplatform.scripting.http;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.holyway.botplatform.config.BotProperties;
import ru.holyway.botplatform.scripting.ScriptLimitException;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Binary responses, binary bodies and multipart uploads against a local server. */
class ScriptHttpClientFilesTest {

  HttpServer server;
  String base;
  final AtomicReference<String> contentType = new AtomicReference<>();
  final AtomicReference<byte[]> received = new AtomicReference<>();
  ScriptHttpClient client;

  @BeforeEach
  void start() throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/bin", exchange -> {
      byte[] body = new byte[3000];
      for (int i = 0; i < body.length; i++) {
        body[i] = (byte) i;
      }
      exchange.getResponseHeaders().add("Content-Type", "audio/mpeg");
      exchange.sendResponseHeaders(200, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    server.createContext("/echo", exchange -> {
      contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
      received.set(exchange.getRequestBody().readAllBytes());
      exchange.sendResponseHeaders(200, 2);
      exchange.getResponseBody().write("ok".getBytes(StandardCharsets.UTF_8));
      exchange.close();
    });
    server.start();
    base = "http://localhost:" + server.getAddress().getPort();
    // the default limit (1000 bytes) is smaller than the binary response
    client = new ScriptHttpClient(new BotProperties.Http(Duration.ofSeconds(2),
        Duration.ofSeconds(2), 1000, false, List.of()));
  }

  @AfterEach
  void stop() throws Exception {
    client.close();
    server.stop(0);
  }

  @Test
  void binaryResponsesKeepTheirBytesWithTheFileLimit() throws Exception {
    assertThrows(ScriptLimitException.class, () -> client.execute("GET", base + "/bin", Map.of(),
        null));
    ScriptHttpClient.HttpResult result = client.execute(new ScriptHttpClient.Call("GET",
        base + "/bin", Map.of(), null, null, null, 10_000));
    assertEquals(3000, result.bytes().length);
    assertEquals((byte) 255, result.bytes()[255]);
    assertNull(result.body(), "files are not decoded eagerly");
    assertEquals("audio/mpeg", result.headers().get("content-type"));
  }

  @Test
  void binaryBodyIsSentAsIs() throws Exception {
    byte[] data = {0, 1, 2, (byte) 0xff};
    client.execute(new ScriptHttpClient.Call("POST", base + "/echo",
        Map.of("Content-Type", "audio/ogg"), null, data, null, 0));
    assertArrayEquals(data, received.get());
    assertEquals("audio/ogg", contentType.get());
  }

  @Test
  void multipartFormCarriesFilesAndFields() throws Exception {
    byte[] data = "RIFF....WAVE".getBytes(StandardCharsets.US_ASCII);
    client.execute(new ScriptHttpClient.Call("POST", base + "/echo",
        Map.of("Content-Type", "application/json"), null, null, List.of(
            new ScriptHttpClient.Part("model", "whisper-1", null, null, null),
            new ScriptHttpClient.Part("file", null, data, "голос.wav", "audio/wav")), 0));
    assertTrue(contentType.get().startsWith("multipart/form-data; boundary="), contentType.get());
    String body = new String(received.get(), StandardCharsets.UTF_8);
    assertTrue(body.contains("name=\"model\""));
    assertTrue(body.contains("whisper-1"));
    assertTrue(body.contains("name=\"file\"; filename=\"голос.wav\""), body);
    assertTrue(body.contains("Content-Type: audio/wav"));
    assertTrue(body.contains("RIFF....WAVE"));
  }
}
