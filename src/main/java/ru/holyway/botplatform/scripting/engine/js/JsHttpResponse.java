package ru.holyway.botplatform.scripting.engine.js;

import org.graalvm.polyglot.HostAccess;

import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Response object handed to the sandbox; only the exported methods are visible to scripts. */
public final class JsHttpResponse {

  private static final Pattern FILENAME_STAR = Pattern.compile(
      "filename\\*\\s*=\\s*(?:UTF-8|utf-8)''([^;]+)");
  private static final Pattern FILENAME = Pattern.compile("filename\\s*=\\s*\"?([^\";]+)\"?");

  private final int status;
  private String body;
  private final Map<String, String> headers;
  private final byte[] bytes;
  private final String url;
  private final JsHost host;

  public JsHttpResponse(int status, String body, Map<String, String> headers) {
    this(status, body, headers, body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8),
        "", null);
  }

  JsHttpResponse(int status, String body, Map<String, String> headers, byte[] bytes, String url,
                 JsHost host) {
    this.status = status;
    this.body = body;
    this.headers = headers;
    this.bytes = bytes == null ? new byte[0] : bytes;
    this.url = url == null ? "" : url;
    this.host = host;
  }

  @HostAccess.Export
  public int status() {
    return status;
  }

  /** Text of the body; for {@code {file: true}} requests it is decoded only on demand. */
  @HostAccess.Export
  public String body() {
    if (body == null) {
      body = new String(bytes, charset());
    }
    return body;
  }

  @HostAccess.Export
  public int size() {
    return bytes.length;
  }

  @HostAccess.Export
  public String header(String name) {
    return headers.get(name.toLowerCase());
  }

  /** Saves the body as a file of the execution; returns its description (JSON). */
  @HostAccess.Export
  public String file(String name) throws Exception {
    if (host == null) {
      throw new IllegalStateException("Файл ответа недоступен");
    }
    String mime = mimeType();
    String fileName = name == null || name.isBlank() ? fileName(mime) : name;
    return host.keepResponse(bytes, fileName, mime);
  }

  String mimeType() {
    String type = headers.get("content-type");
    if (type == null || type.isBlank()) {
      return "application/octet-stream";
    }
    return type.split(";")[0].strip().toLowerCase();
  }

  private Charset charset() {
    String type = headers.get("content-type");
    if (type != null) {
      Matcher m = Pattern.compile("charset=\"?([\\w.-]+)", Pattern.CASE_INSENSITIVE).matcher(type);
      if (m.find()) {
        try {
          return Charset.forName(m.group(1));
        } catch (Exception ignored) {
          // unknown charset: UTF-8
        }
      }
    }
    return StandardCharsets.UTF_8;
  }

  /** Content-Disposition file name, else the last URL segment, else "file". */
  String fileName(String mime) {
    String disposition = headers.get("content-disposition");
    if (disposition != null) {
      Matcher star = FILENAME_STAR.matcher(disposition);
      if (star.find()) {
        return java.net.URLDecoder.decode(star.group(1).strip(), StandardCharsets.UTF_8);
      }
      Matcher plain = FILENAME.matcher(disposition);
      if (plain.find()) {
        return plain.group(1).strip();
      }
    }
    String name = "";
    try {
      String path = URI.create(url.trim()).getPath();
      if (path != null) {
        name = path.substring(path.lastIndexOf('/') + 1);
      }
    } catch (Exception ignored) {
      // malformed URL: default name
    }
    if (name.isBlank()) {
      name = "file";
    }
    if (!name.contains(".")) {
      String ext = switch (mime) {
        case "audio/mpeg" -> "mp3";
        case "audio/ogg", "audio/opus" -> "ogg";
        case "audio/wav", "audio/x-wav", "audio/wave" -> "wav";
        case "audio/mp4", "audio/x-m4a" -> "m4a";
        case "video/mp4" -> "mp4";
        case "image/jpeg" -> "jpg";
        case "image/png" -> "png";
        case "image/gif" -> "gif";
        case "image/webp" -> "webp";
        case "application/pdf" -> "pdf";
        case "application/json" -> "json";
        case "text/plain" -> "txt";
        case "text/csv" -> "csv";
        default -> "";
      };
      if (!ext.isEmpty()) {
        name += "." + ext;
      }
    }
    return name;
  }
}
