package ru.holyway.botplatform.scripting.engine.js;

import org.graalvm.polyglot.HostAccess;

import java.util.Map;

/** Response object handed to the sandbox; only the exported methods are visible to scripts. */
public final class JsHttpResponse {

  private final int status;
  private final String body;
  private final Map<String, String> headers;

  public JsHttpResponse(int status, String body, Map<String, String> headers) {
    this.status = status;
    this.body = body;
    this.headers = headers;
  }

  @HostAccess.Export
  public int status() {
    return status;
  }

  @HostAccess.Export
  public String body() {
    return body;
  }

  @HostAccess.Export
  public String header(String name) {
    return headers.get(name.toLowerCase());
  }
}
