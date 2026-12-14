package ru.holyway.botplatform.scripting.util;

import com.jayway.jsonpath.JsonPath;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import ru.holyway.botplatform.config.BotProperties;
import ru.holyway.botplatform.scripting.ScriptContext;
import ru.holyway.botplatform.scripting.http.ScriptHttpClient;
import us.codecraft.xsoup.Xsoup;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class Request {

  private static final Logger LOGGER = LoggerFactory.getLogger(Request.class);

  /** Used only when a script runs without platform services (unit tests). */
  private static volatile ScriptHttpClient fallbackClient;

  private static ScriptHttpClient client(ScriptContext ctx) {
    if (ctx.hasServices()) {
      return ctx.services().http();
    }
    if (fallbackClient == null) {
      synchronized (Request.class) {
        if (fallbackClient == null) {
          fallbackClient = new ScriptHttpClient(new BotProperties.Http(Duration.ofSeconds(10),
              Duration.ofSeconds(30), 5_000_000, true, java.util.List.of("instaprovider")));
        }
      }
    }
    return fallbackClient;
  }

  private Map<String, Object> params = new HashMap<>();
  private Map<String, Object> headers = new HashMap<>();

  private boolean isLast = false;

  private Object body = "";


  private Object url = "";

  private HttpMethod method;

  public static Function<ScriptContext, String> encode(Object o) {
    return scriptContext -> {
      String url;
      if (o instanceof Function) {
        url = ((Function<ScriptContext, String>) o).apply(scriptContext);
      } else {
        url = String.valueOf(o);
      }
      try {
        return URLEncoder.encode(url, "UTF-8");
      } catch (UnsupportedEncodingException e) {
        LOGGER.error("Unsupported encoding", e);
        return url;
      }
    };
  }

  public static Function<ScriptContext, String> decode(Object o) {
    return scriptContext -> {
      String text;
      if (o instanceof Function) {
        text = ((Function<ScriptContext, String>) o).apply(scriptContext);
      } else {
        text = String.valueOf(o);
      }
      try {
        return URLDecoder.decode(text, "UTF-8");
      } catch (UnsupportedEncodingException e) {
        LOGGER.error("Unsupported encoding", e);
        return text;
      }
    };
  }

  public Request param(String key, Object value) {
    this.params.put(key, value);
    return this;
  }

  public Request body(Object body) {
    this.body = body;
    return this;
  }

  public Request header(String key, Object value) {
    this.headers.put(key, value);
    return this;
  }

  public Request url(Object url) {
    this.url = url;
    return this;
  }

  private Request setMethod(HttpMethod method) {
    this.method = method;
    return this;
  }

  private Function<ScriptContext, String> performRequest() {
    return scriptContext -> {
      final String url = this.url instanceof Function ? ((Function<ScriptContext, String>) this.url).apply(scriptContext) : String.valueOf(this.url);
      final String body = this.body instanceof Function ? ((Function<ScriptContext, String>) this.body).apply(scriptContext) : String.valueOf(this.body);

      if (isLast && scriptContext.getContextValue("request") != null) {
        return scriptContext.getContextValue("request");
      }

      Map<String, String> headers = new LinkedHashMap<>();
      for (Map.Entry<String, Object> header : this.headers.entrySet()) {
        headers.put(header.getKey(), resolve(header.getValue(), scriptContext));
      }

      String payload = null;
      if (body != null && !body.isBlank()) {
        payload = body;
      } else if (!this.params.isEmpty()) {
        StringJoiner form = new StringJoiner("&");
        for (Map.Entry<String, Object> param : this.params.entrySet()) {
          form.add(URLEncoder.encode(param.getKey(), StandardCharsets.UTF_8) + "="
              + URLEncoder.encode(String.valueOf(resolve(param.getValue(), scriptContext)),
              StandardCharsets.UTF_8));
        }
        payload = form.toString();
        headers.putIfAbsent("Content-Type", "application/x-www-form-urlencoded");
      }

      final ScriptHttpClient.HttpResult result;
      try {
        result = client(scriptContext).execute(method.name(), url, headers, payload);
      } catch (Exception e) {
        LOGGER.warn("Script request to {} failed: {}", url, e.getMessage());
        throw new RuntimeException(e.getMessage(), e);
      }
      if (!result.ok()) {
        String snippet = result.body().length() > 300 ? result.body().substring(0, 300) : result.body();
        throw new RuntimeException(result.status() + " from " + url + ": " + snippet);
      }
      scriptContext.setContextValue("request", result.body());
      return result.body();
    };
  }

  private static String resolve(Object value, ScriptContext ctx) {
    if (value instanceof Function) {
      Object resolved = ((Function<ScriptContext, Object>) value).apply(ctx);
      return resolved == null ? null : String.valueOf(resolved);
    }
    return String.valueOf(value);
  }

  public TextJoiner asJson(Object jsonPath) {
    return TextJoiner.text(scriptContext -> {
      final String response = performRequest().apply(scriptContext);
      String stringPath = jsonPath instanceof String ? String.valueOf(jsonPath) : ((Function<ScriptContext, String>) jsonPath).apply(scriptContext);
      Object res = JsonPath.read(response, stringPath);
      return String.valueOf(res);
    });
  }

  public TextJoiner asHtml(String startTag, String endTag) {
    return TextJoiner.text(scriptContext -> {

      final String response = performRequest().apply(scriptContext);

      Pattern pattern = Pattern.compile("^(.)*(" + startTag + ")(.*)(" + endTag + ")(.)*$", Pattern.MULTILINE);

      Matcher m = SafeRegex.matcher(pattern, response.replace(" ", "_"));
      if (m.find()) {
        return m.group(3).replaceAll("_", " ");
      } else {
        return "Not found";
      }
    });
  }

  public TextJoiner asXpath(String xpath) {
    return asXPath(xpath);
  }

  public TextJoiner asXPath(String xpath) {
    return TextJoiner.text(scriptContext -> {

      final String response = performRequest().apply(scriptContext);

      Document document = Jsoup.parse(response);
      List<Element> nodes = Xsoup.compile(xpath).evaluate(document).getElements();
      if (nodes != null && !nodes.isEmpty()) {
        return nodes.get(0).text();
      }
      return null;
    });
  }

  /** Attribute of the first element matching {@code xpath}, e.g. {@code ("//meta[@property='og:title']", "content")}. */
  public TextJoiner asXPath(String xpath, String attribute) {
    return TextJoiner.text(scriptContext -> {
      final String response = performRequest().apply(scriptContext);
      List<Element> nodes = Xsoup.compile(xpath).evaluate(Jsoup.parse(response)).getElements();
      if (nodes != null && !nodes.isEmpty()) {
        String value = nodes.get(0).attr(attribute);
        return value.isEmpty() ? null : value;
      }
      return null;
    });
  }

  public TextJoiner asXpath(String xpath, String attribute) {
    return asXPath(xpath, attribute);
  }

  public TextJoiner asString() {
    return TextJoiner.text(scriptContext -> performRequest().apply(scriptContext));
  }

  public Request post(Object url) {
    return setMethod(HttpMethod.POST).url(url);
  }

  public Request get(Object url) {
    return setMethod(HttpMethod.GET).url(url);
  }

  public static Request request() {
    return new Request();
  }

  public Request last() {
    this.isLast = true;
    return this;
  }

}
