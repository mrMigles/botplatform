package ru.holyway.botplatform.scripting.engine.js;

import ru.holyway.botplatform.runtime.SentMessages;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.graalvm.polyglot.HostAccess;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import ru.holyway.botplatform.scripting.ScriptLimitException;
import ru.holyway.botplatform.scripting.ScriptServices;
import ru.holyway.botplatform.scripting.http.ScriptHttpClient;
import us.codecraft.xsoup.Xsoup;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The single bridge between a sandboxed v2 script and the platform. Only methods annotated with
 * {@link HostAccess.Export} are callable from JavaScript, and only the bootstrap closure holds a
 * reference to this object. Every side effect is checked against the current phase: top level
 * code and filters can not send messages, write data or call HTTP.
 */
public final class JsHost {

  /** Abstraction over HTTP so the AI harness can mock external APIs. */
  @FunctionalInterface
  public interface HttpExecutor {
    ScriptHttpClient.HttpResult execute(ScriptHttpClient.Call call) throws Exception;
  }

  public record Registration(String kind, String detail) {
  }

  public record Schedule(String type, String spec, String zone) {
  }

  static final ObjectMapper JSON = new ObjectMapper();
  private static final int MAX_LOG_LINES = 50;
  /** Bot API getFile limit. */
  static final long MAX_FILE_BYTES = 20L * 1024 * 1024;
  /**
   * File buffer of one execution (downloaded, converted, generated files together). A worker
   * runs the updates of its queue one at a time, so this is the buffer of each worker queue.
   */
  static final long MAX_FILES_TOTAL = 50L * 1024 * 1024;
  static final int MAX_FILES = 10;
  private static final java.util.Set<String> FILE_KINDS = java.util.Set.of("document", "audio",
      "voice", "photo", "video", "animation");

  /** A file held by the host for the current execution; scripts only see its handle. */
  record Blob(byte[] data, String name, String mimeType) {
  }

  private final ScriptServices services;
  private final HttpExecutor http;
  private final ChatGateway gateway;
  private final String chatId;
  private final long ownerId;
  private final String eventJson;
  private final String botUsername;
  private final String callbackId;
  private final Runnable onCallbackAnswered;
  private final ZoneId defaultZone;

  private final List<Registration> registrations = new ArrayList<>();
  private final List<Schedule> schedules = new ArrayList<>();
  private final List<String> logs = new ArrayList<>();
  private final List<Blob> files = new ArrayList<>();
  private long filesBytes;
  private Integer order;
  private String phase = "register";
  private int actions;

  public JsHost(ScriptServices services, HttpExecutor http, ChatGateway gateway, String chatId,
                long ownerId, String eventJson, String botUsername, String callbackId,
                Runnable onCallbackAnswered, ZoneId defaultZone) {
    this.services = services;
    this.http = http;
    this.gateway = gateway;
    this.chatId = chatId;
    this.ownerId = ownerId;
    this.eventJson = eventJson;
    this.botUsername = botUsername == null ? "" : botUsername;
    this.callbackId = callbackId;
    this.onCallbackAnswered = onCallbackAnswered;
    this.defaultZone = defaultZone;
  }

  // ------------------------------------------------------------ registration (top level)

  @HostAccess.Export
  public void register(String kind, String detail) {
    if (!"register".equals(phase)) {
      throw new IllegalStateException("Обработчики регистрируются только на верхнем уровне скрипта");
    }
    registrations.add(new Registration(kind, detail));
  }

  @HostAccess.Export
  public void registerSchedule(String type, String spec, String zone) {
    if (!"register".equals(phase)) {
      throw new IllegalStateException("Расписания регистрируются только на верхнем уровне скрипта");
    }
    schedules.add(new Schedule(type, spec, zone));
  }

  @HostAccess.Export
  public void setOrder(int value) {
    this.order = value;
  }

  @HostAccess.Export
  public void setPhase(String value) {
    this.phase = value;
  }

  @HostAccess.Export
  public String chatId() {
    return chatId;
  }

  @HostAccess.Export
  public String botUsername() {
    return botUsername;
  }

  // ------------------------------------------------------------ guards

  private void requireHandle(String what) {
    if (!"handle".equals(phase)) {
      throw new IllegalStateException(what + " доступно только внутри обработчика "
          + "(on.*, every, cron), а не на верхнем уровне скрипта или в фильтре");
    }
  }

  /**
   * Admin actions in the script's own chat need an admin author, except on messages the scripts
   * sent themselves (other chats are checked by {@link #action} already).
   */
  private void ownChatAdmin(String targetChat, Integer messageId) {
    if (targetChat == null || !targetChat.equals(chatId)) {
      return;
    }
    if (messageId != null && SentMessages.sentByScript(chatId, messageId)) {
      return;
    }
    services.checkOwnChatAdmin(chatId, ownerId, null);
  }

  private void action(String what, String targetChat, boolean admin) {
    requireHandle(what);
    if (++actions > services.maxActionsPerExecution()) {
      throw new ScriptLimitException("Превышен лимит действий за одно выполнение ("
          + services.maxActionsPerExecution() + ")");
    }
    if (targetChat != null && !targetChat.equals(chatId)) {
      services.checkChatAccess(chatId, ownerId, targetChat, admin);
    }
  }

  // ------------------------------------------------------------ telegram

  private Runnable cancelTyping;
  private boolean typingFinished;

  @HostAccess.Export
  public synchronized void typing() {
    action("Индикатор набора текста", chatId, false);
    if (!typingFinished && cancelTyping == null) {
      cancelTyping = gateway.startTyping(chatId);
    }
  }

  synchronized void stopTyping() {
    typingFinished = true;
    if (cancelTyping != null) {
      cancelTyping.run();
      cancelTyping = null;
    }
  }

  private void sending(String what, String chat) {
    action(what, chat, false);
    if (chatId.equals(chat)) stopTyping();
  }

  @HostAccess.Export
  public int send(String chat, String text, String optionsJson) throws Exception {
    sending("Отправка сообщений", chat);
    return SentMessages.sent(chat, gateway.send(chat, text, options(optionsJson)));
  }

  @HostAccess.Export
  public int sendMedia(String kind, String chat, String url, String caption, String optionsJson)
      throws Exception {
    sending("Отправка медиа", chat);
    return SentMessages.sent(chat, gateway.sendMedia(kind, chat, url, caption,
        options(optionsJson)));
  }

  @HostAccess.Export
  public int sendFile(String kind, String chat, int handle, String caption, String optionsJson)
      throws Exception {
    if (!FILE_KINDS.contains(kind)) {
      throw new IllegalArgumentException("Неизвестный тип медиа: " + kind);
    }
    sending("Отправка файлов", chat);
    Blob blob = blob(handle);
    return SentMessages.sent(chat, gateway.sendFile(kind, chat, blob.data(), blob.name(),
        caption, options(optionsJson)));
  }

  @HostAccess.Export
  public int sendSticker(String chat, String fileId, String optionsJson) throws Exception {
    sending("Отправка стикеров", chat);
    return SentMessages.sent(chat, gateway.sendSticker(chat, fileId, options(optionsJson)));
  }

  @HostAccess.Export
  public int sendRandomSticker(String chat, String set, String emoji, String optionsJson)
      throws Exception {
    sending("Отправка стикеров", chat);
    return SentMessages.sent(chat, gateway.sendRandomSticker(chat, set, emoji,
        options(optionsJson)));
  }

  @HostAccess.Export
  public int sendDice(String chat, String emoji, String optionsJson) throws Exception {
    sending("Отправка кубика", chat);
    return SentMessages.sent(chat, gateway.sendDice(chat, emoji, options(optionsJson)));
  }

  @HostAccess.Export
  public void editMessage(String chat, int messageId, String text, String optionsJson)
      throws Exception {
    action("Редактирование сообщений", chat, true);
    ownChatAdmin(chat, messageId);
    gateway.edit(chat, messageId, text, options(optionsJson));
  }

  @HostAccess.Export
  public void deleteMessage(String chat, int messageId) throws Exception {
    action("Удаление сообщений", chat, true);
    ownChatAdmin(chat, messageId);
    gateway.delete(chat, messageId);
  }

  @HostAccess.Export
  public int forward(String toChat, String fromChat, int messageId) throws Exception {
    sending("Пересылка сообщений", toChat);
    if (!fromChat.equals(chatId)) {
      services.checkChatAccess(chatId, ownerId, fromChat, false);
    }
    return SentMessages.sent(toChat, gateway.forward(toChat, fromChat, messageId));
  }

  @HostAccess.Export
  public void pin(String chat, int messageId) throws Exception {
    action("Закрепление сообщений", chat, true);
    ownChatAdmin(chat, null);
    gateway.pin(chat, messageId);
  }

  @HostAccess.Export
  public void setTitle(String chat, String title) throws Exception {
    action("Смена названия чата", chat, true);
    ownChatAdmin(chat, null);
    gateway.setTitle(chat, title);
  }

  @HostAccess.Export
  public void answerCallback(String text, boolean alert) throws Exception {
    requireHandle("Ответ на нажатие кнопки");
    if (callbackId == null) {
      throw new IllegalStateException("q.answer() доступен только в on.callback");
    }
    gateway.answerCallback(callbackId, text, alert);
    if (onCallbackAnswered != null) {
      onCallbackAnswered.run();
    }
  }

  static ChatGateway.SendOptions options(String json) throws Exception {
    if (json == null || json.isBlank() || json.equals("{}")) {
      return ChatGateway.SendOptions.none();
    }
    JsonNode node = JSON.readTree(json);
    String parseMode = null;
    if (node.path("html").asBoolean(false)) {
      parseMode = "HTML";
    } else if (node.hasNonNull("parse")) {
      String parse = node.get("parse").asText();
      parseMode = switch (parse.toLowerCase()) {
        case "html" -> "HTML";
        case "markdown" -> "Markdown";
        case "markdownv2" -> "MarkdownV2";
        default -> throw new IllegalArgumentException("parse: HTML, Markdown или MarkdownV2");
      };
    } else if (node.path("markdown").asBoolean(false)) {
      parseMode = "MarkdownV2";
    }
    List<List<ChatGateway.Button>> buttons = new ArrayList<>();
    JsonNode rows = node.path("buttons");
    if (rows.isArray()) {
      for (JsonNode row : rows) {
        List<ChatGateway.Button> line = new ArrayList<>();
        Iterable<JsonNode> cells = row.isArray() ? row : List.of(row);
        for (JsonNode cell : cells) {
          String text = cell.path("text").asText("");
          if (text.isEmpty()) {
            throw new IllegalArgumentException("У кнопки нет text");
          }
          String data = cell.hasNonNull("data") ? cell.get("data").asText() : null;
          if (data != null && data.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 64) {
            throw new IllegalArgumentException("data кнопки длиннее 64 байт: " + data);
          }
          String url = cell.hasNonNull("url") ? cell.get("url").asText() : null;
          if (url == null) {
            ReservedCallbacks.check(data == null ? text : data);
          }
          line.add(new ChatGateway.Button(text, data, url));
        }
        if (!line.isEmpty()) {
          buttons.add(line);
        }
      }
    }
    Integer replyTo = node.hasNonNull("replyTo") ? node.get("replyTo").asInt() : null;
    return new ChatGateway.SendOptions(parseMode, buttons, replyTo,
        node.path("silent").asBoolean(false), node.path("preview").asBoolean(true));
  }

  // ------------------------------------------------------------ data

  private void requireRead(String what) {
    if ("register".equals(phase)) {
      throw new IllegalStateException(what + " недоступно на верхнем уровне скрипта — "
          + "используйте внутри обработчика");
    }
  }

  @HostAccess.Export
  public Object kvGet(String key) {
    requireRead("Чтение store");
    Object value = services.kv().get(chatId, key);
    if (value == null || value instanceof String || value instanceof Boolean) {
      return value;
    }
    if (value instanceof Number n) {
      return n instanceof Double || n instanceof Float ? (Object) n.doubleValue() : (Object) n.longValue();
    }
    return String.valueOf(value);
  }

  @HostAccess.Export
  public void kvSet(String key, Object value) {
    requireHandle("Запись в store");
    if (value != null && !(value instanceof String) && !(value instanceof Number)
        && !(value instanceof Boolean)) {
      throw new IllegalArgumentException("store.set принимает строки, числа и boolean");
    }
    if (value instanceof String s && s.length() > 100_000) {
      throw new ScriptLimitException("Значение для store больше 100000 символов");
    }
    services.kv().put(chatId, key, value);
  }

  @HostAccess.Export
  public long kvIncr(String key, double delta) {
    requireHandle("Запись в store");
    return services.kv().increment(chatId, key, (long) delta);
  }

  @HostAccess.Export
  public boolean kvDel(String key) {
    requireHandle("Запись в store");
    return services.kv().remove(chatId, key);
  }

  @HostAccess.Export
  public String kvList() throws Exception {
    requireRead("Чтение store");
    return JSON.writeValueAsString(services.kv().list(chatId, 200));
  }

  @HostAccess.Export
  public String secret(String name) {
    requireRead("Чтение секретов");
    String value = services.mayReadChatSecrets(chatId, ownerId)
        ? services.secrets().get(chatId, name) : null;
    if (value == null && ownerId != 0) {
      value = services.secrets().get(String.valueOf(ownerId), name);
    }
    return value;
  }

  // ------------------------------------------------------------ http & parsing

  @HostAccess.Export
  public JsHttpResponse http(String requestJson) throws Exception {
    action("HTTP запросы", null, false);
    JsonNode request = JSON.readTree(requestJson);
    Map<String, String> headers = new LinkedHashMap<>();
    if (request.has("headers")) {
      Map<String, Object> raw = JSON.convertValue(request.get("headers"),
          new TypeReference<Map<String, Object>>() { });
      raw.forEach((k, v) -> headers.put(k, v == null ? null : String.valueOf(v)));
    }
    String body = request.hasNonNull("body") ? request.get("body").asText() : null;
    byte[] rawBody = null;
    if (request.hasNonNull("bodyFile")) {
      Blob blob = blob(request.get("bodyFile").asInt());
      rawBody = blob.data();
      if (headers.keySet().stream().noneMatch(h -> h.equalsIgnoreCase("Content-Type"))) {
        headers.put("Content-Type", blob.mimeType());
      }
    }
    List<ScriptHttpClient.Part> parts = null;
    if (request.has("form")) {
      parts = new ArrayList<>();
      for (JsonNode field : request.get("form")) {
        String name = field.path("name").asText();
        if (field.hasNonNull("file")) {
          Blob blob = blob(field.get("file").asInt());
          parts.add(new ScriptHttpClient.Part(name, null, blob.data(), blob.name(),
              blob.mimeType()));
        } else {
          parts.add(new ScriptHttpClient.Part(name, field.path("value").asText(""), null, null,
              null));
        }
      }
    }
    boolean file = request.path("file").asBoolean(false);
    ScriptHttpClient.HttpResult result = http.execute(new ScriptHttpClient.Call(
        request.path("method").asText("GET"), request.path("url").asText(), headers, body,
        rawBody, parts, file ? MAX_FILE_BYTES : 0));
    return new JsHttpResponse(result.status(), result.body(), result.headers(), result.bytes(),
        request.path("url").asText(), this);
  }

  /** Keeps a response body as a script file ({@code r.file()}). */
  String keepResponse(byte[] data, String name, String mimeType) throws Exception {
    return keep(data, safeName(name, "file"), mimeType == null || mimeType.isBlank()
        ? "application/octet-stream" : mimeType);
  }

  @HostAccess.Export
  public String cssSelect(String html, String css) {
    Element element = Jsoup.parse(html).selectFirst(css);
    return element == null ? null : element.text();
  }

  @HostAccess.Export
  public String cssSelectAll(String html, String css) throws Exception {
    return JSON.writeValueAsString(Jsoup.parse(html).select(css).stream().limit(200)
        .map(Element::text).toList());
  }

  @HostAccess.Export
  public String cssAttr(String html, String css, String attribute) {
    Element element = Jsoup.parse(html).selectFirst(css);
    if (element == null || !element.hasAttr(attribute)) {
      return null;
    }
    return element.attr(attribute);
  }

  @HostAccess.Export
  public String xpath(String html, String expression) {
    List<Element> nodes = Xsoup.compile(expression).evaluate(Jsoup.parse(html)).getElements();
    return nodes == null || nodes.isEmpty() ? null : nodes.get(0).text();
  }

  // ------------------------------------------------------------ files & media

  private Blob blob(int handle) {
    if (handle < 0 || handle >= files.size()) {
      throw new IllegalArgumentException("Файл не найден: передайте объект из files.download, "
          + "files.fromText или media.convert");
    }
    return files.get(handle);
  }

  private String keep(byte[] data, String name, String mimeType) throws Exception {
    if (files.size() >= MAX_FILES) {
      throw new ScriptLimitException("Не больше " + MAX_FILES + " файлов за одно выполнение");
    }
    if (data.length > MAX_FILE_BYTES) {
      throw new ScriptLimitException("Файл больше " + MAX_FILE_BYTES / (1024 * 1024) + " МБ");
    }
    if (filesBytes + data.length > MAX_FILES_TOTAL) {
      throw new ScriptLimitException("Файлы за одно выполнение больше "
          + MAX_FILES_TOTAL / (1024 * 1024) + " МБ");
    }
    filesBytes += data.length;
    files.add(new Blob(data, name, mimeType));
    Map<String, Object> info = new LinkedHashMap<>();
    info.put("handle", files.size() - 1);
    info.put("name", name);
    info.put("mimeType", mimeType);
    info.put("size", data.length);
    return JSON.writeValueAsString(info);
  }

  static String safeName(String name, String fallback) {
    String clean = name == null ? "" : name.replaceAll("[\\\\/\\x00-\\x1f\"]", "_").strip();
    if (clean.isEmpty()) {
      clean = fallback;
    }
    return clean.length() > 100 ? clean.substring(clean.length() - 100) : clean;
  }

  static String withExtension(String name, String extension) {
    int dot = name.lastIndexOf('.');
    String base = dot > 0 ? name.substring(0, dot) : name;
    return base + "." + extension;
  }

  /** Downloads a file of the current update (or any file id the bot can see). */
  @HostAccess.Export
  public String fileDownload(String fileId, String name, String mimeType) throws Exception {
    action("Скачивание файлов", null, false);
    if (fileId == null || fileId.isBlank()) {
      throw new IllegalArgumentException("files.download: нет file id");
    }
    byte[] data = gateway.download(fileId, MAX_FILE_BYTES);
    return keep(data, safeName(name, "file"), mimeType == null || mimeType.isBlank()
        ? "application/octet-stream" : mimeType);
  }

  @HostAccess.Export
  public String fileFromText(String text, String name, String mimeType) throws Exception {
    requireHandle("Создание файлов");
    return keep(text.getBytes(java.nio.charset.StandardCharsets.UTF_8),
        safeName(name, "file.txt"), mimeType == null || mimeType.isBlank()
            ? "text/plain" : mimeType);
  }

  @HostAccess.Export
  public String fileText(int handle) {
    requireHandle("Чтение файлов");
    byte[] data = blob(handle).data();
    if (data.length > 1_000_000) {
      throw new ScriptLimitException("file.text(): файл больше 1 МБ");
    }
    return new String(data, java.nio.charset.StandardCharsets.UTF_8);
  }

  @HostAccess.Export
  public String fileBase64(int handle) {
    requireHandle("Чтение файлов");
    byte[] data = blob(handle).data();
    if (data.length > 3_000_000) {
      throw new ScriptLimitException("file.base64(): файл больше 3 МБ");
    }
    return java.util.Base64.getEncoder().encodeToString(data);
  }

  /** Converts a held file: {@code voice} (OGG/Opus voice message) or {@code mp3}. */
  @HostAccess.Export
  public String mediaConvert(int handle, String target) throws Exception {
    action("Конвертация медиа", null, false);
    Blob blob = blob(handle);
    var result = gateway.convert(blob.data(), target);
    return keep(result.data(), withExtension(blob.name(), result.extension()),
        result.mimeType());
  }

  @HostAccess.Export
  public String formatTime(double millis, String pattern, String zone) {
    ZoneId id = zone == null || zone.isBlank() ? defaultZone : ZoneId.of(zone);
    return DateTimeFormatter.ofPattern(pattern).withZone(id)
        .format(Instant.ofEpochMilli((long) millis));
  }

  @HostAccess.Export
  public void log(String line) {
    if (logs.size() < MAX_LOG_LINES) {
      logs.add(line.length() > 500 ? line.substring(0, 500) + "…" : line);
    }
  }

  // ------------------------------------------------------------ java side accessors

  public String eventJson() {
    return eventJson;
  }

  public List<Registration> registrations() {
    return registrations;
  }

  public List<Schedule> schedules() {
    return schedules;
  }

  public Integer order() {
    return order;
  }

  public List<String> logs() {
    return logs;
  }

  public int actions() {
    return actions;
  }

  void enterRegisterPhase() {
    this.phase = "register";
  }
}
