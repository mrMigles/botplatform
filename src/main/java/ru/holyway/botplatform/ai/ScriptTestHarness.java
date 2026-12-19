package ru.holyway.botplatform.ai;

import com.fasterxml.jackson.databind.JsonNode;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.Dice;
import org.telegram.telegrambots.meta.api.objects.Document;
import org.telegram.telegrambots.meta.api.objects.PhotoSize;
import org.telegram.telegrambots.meta.api.objects.Video;
import org.telegram.telegrambots.meta.api.objects.Voice;
import org.telegram.telegrambots.meta.api.objects.Audio;
import org.telegram.telegrambots.meta.api.objects.stickers.Sticker;
import ru.holyway.botplatform.runtime.IsolatedScriptServices;
import ru.holyway.botplatform.scripting.engine.HandleResult;
import ru.holyway.botplatform.scripting.engine.ScriptEvent;
import ru.holyway.botplatform.scripting.engine.js.JsCompiledScript;
import ru.holyway.botplatform.scripting.engine.js.JsHost;
import ru.holyway.botplatform.scripting.engine.js.RecordingChatGateway;
import ru.holyway.botplatform.scripting.http.ScriptHttpClient;
import ru.holyway.botplatform.storage.ScriptRecord;
import ru.holyway.botplatform.storage.SecretStore;
import ru.holyway.botplatform.telegram.TelegramMessageEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Runs the test cases written by the AI agent against a fake chat: recorded Telegram actions,
 * an isolated store and mocked HTTP. Nothing reaches the real chat or the internet.
 */
public class ScriptTestHarness {

  /** A compiled script of the feature under test. */
  public record Unit(ScriptRecord record, JsCompiledScript compiled) {
  }

  public record Result(String name, boolean passed, String details) {
  }

  private final SecretStore secrets;
  private final int maxActions;

  public ScriptTestHarness(SecretStore secrets, int maxActions) {
    this.secrets = secrets;
    this.maxActions = maxActions;
  }

  public List<Result> run(String chatId, List<Unit> units, JsonNode tests) {
    List<Result> results = new ArrayList<>();
    if (tests == null || !tests.isArray() || tests.isEmpty()) {
      results.add(new Result("tests", false, "Нет тестов: добавьте 2-6 тестов в поле tests"));
      return results;
    }
    int index = 0;
    for (JsonNode test : tests) {
      String name = test.path("name").asText("test " + (++index));
      try {
        results.add(runOne(chatId, units, test, name));
      } catch (Exception e) {
        results.add(new Result(name, false, "Ошибка теста: " + e.getMessage()));
      }
    }
    return results;
  }

  private Result runOne(String chatId, List<Unit> units, JsonNode test, String name) {
    RecordingChatGateway gateway = new RecordingChatGateway();
    IsolatedScriptServices services = new IsolatedScriptServices(secrets, maxActions);
    test.path("store").fields().forEachRemaining(e -> services.kv().put(chatId, e.getKey(),
        e.getValue().isNumber() ? (Object) e.getValue().numberValue() : e.getValue().isTextual()
            ? e.getValue().asText() : e.getValue().toString()));
    List<String> httpCalls = new ArrayList<>();
    JsHost.HttpExecutor http = mockHttp(test.path("http"), httpCalls);
    JsonNode event = test.path("event");
    String type = event.path("type").asText("message");
    boolean handled = false;
    List<String> logs = new ArrayList<>();
    String error = null;
    try {
      if (type.equals("schedule")) {
        int target = event.path("index").asInt(0);
        int seen = 0;
        for (Unit unit : units) {
          int count = unit.compiled().schedules().size();
          if (target < seen + count) {
            ScriptEvent scheduleEvent = new ScriptEvent(ScriptEvent.Kind.SCHEDULE, chatId,
                new TelegramMessageEntity(message(chatId, JsonNodeEmpty.INSTANCE, 1), null, null));
            logs.addAll(unit.compiled().runSchedule(target - seen, scheduleEvent, services,
                unit.record(), gateway, http));
            handled = true;
            break;
          }
          seen += count;
        }
        if (!handled) {
          return new Result(name, false, "Нет расписания с индексом " + target);
        }
      } else {
        ScriptEvent scriptEvent = event(chatId, event, type);
        for (Unit unit : units) {
          if (!unit.compiled().mayHandle(scriptEvent)) {
            continue;
          }
          JsCompiledScript.Run run = unit.compiled().run(scriptEvent, services, unit.record(),
              gateway, http);
          logs.addAll(run.logs());
          if (run.result() != HandleResult.SKIPPED) {
            handled = true;
          }
          if (run.result() == HandleResult.STOP) {
            break;
          }
        }
      }
    } catch (Exception e) {
      error = e.getMessage();
    }
    List<RecordingChatGateway.Action> actions = gateway.actions();
    String actual = "handled=" + handled + ", actions=" + actions.stream()
        .map(RecordingChatGateway.Action::describe).toList()
        + (httpCalls.isEmpty() ? "" : ", http=" + httpCalls)
        + (logs.isEmpty() ? "" : ", log=" + logs);
    if (error != null) {
      return new Result(name, false, "Ошибка выполнения: " + error + "; " + actual);
    }
    String mismatch = check(test.path("expect"), handled, actions);
    return mismatch == null ? new Result(name, true, actual)
        : new Result(name, false, mismatch + "; фактически: " + actual);
  }

  static String check(JsonNode expect, boolean handled, List<RecordingChatGateway.Action> actions) {
    if (expect.has("handled") && expect.get("handled").asBoolean() != handled) {
      return "ожидалось handled=" + expect.get("handled").asBoolean();
    }
    if (expect.path("no_actions").asBoolean(false) && !actions.isEmpty()) {
      return "ожидалось, что действий не будет";
    }
    if (expect.has("min_actions") && actions.size() < expect.get("min_actions").asInt()) {
      return "ожидалось минимум " + expect.get("min_actions").asInt() + " действий";
    }
    int position = 0;
    for (JsonNode expected : expect.path("actions")) {
      boolean found = false;
      while (position < actions.size()) {
        RecordingChatGateway.Action action = actions.get(position++);
        if (matches(expected, action)) {
          found = true;
          break;
        }
      }
      if (!found) {
        return "не найдено действие " + expected;
      }
    }
    return null;
  }

  static boolean matches(JsonNode expected, RecordingChatGateway.Action action) {
    if (expected.has("type") && !expected.get("type").asText().equalsIgnoreCase(action.type())) {
      return false;
    }
    if (expected.has("text_contains")) {
      String text = action.text() == null ? "" : action.text().toLowerCase(Locale.ROOT);
      if (!text.contains(expected.get("text_contains").asText().toLowerCase(Locale.ROOT))) {
        return false;
      }
    }
    if (expected.path("has_buttons").asBoolean(false)) {
      return action.options() != null && action.options().buttons() != null
          && !action.options().buttons().isEmpty();
    }
    return true;
  }

  private static JsHost.HttpExecutor mockHttp(JsonNode mocks, List<String> calls) {
    return call -> {
      String method = call.method();
      String url = call.url();
      String sent = call.parts() != null ? " form[" + call.parts().stream()
          .map(p -> p.name() + (p.data() != null ? "=file:" + p.fileName() : ""))
          .collect(java.util.stream.Collectors.joining(",")) + "]"
          : call.rawBody() != null ? " file(" + call.rawBody().length + " bytes)" : "";
      calls.add(method + " " + url + sent);
      for (JsonNode mock : mocks) {
        String part = mock.path("url_contains").asText("");
        if (url.contains(part)) {
          JsonNode responseBody = mock.path("body");
          String text = responseBody.isTextual() ? responseBody.asText() : responseBody.toString();
          Map<String, String> headers = new java.util.LinkedHashMap<>();
          if (mock.hasNonNull("content_type")) {
            headers.put("content-type", mock.get("content_type").asText());
          }
          mock.path("headers").fields().forEachRemaining(h ->
              headers.put(h.getKey().toLowerCase(Locale.ROOT), h.getValue().asText()));
          return new ScriptHttpClient.HttpResult(mock.path("status").asInt(200), text, headers);
        }
      }
      throw new IllegalStateException("HTTP запрос не замокан в тесте: " + method + " " + url
          + " (добавьте его в \"http\")");
    };
  }

  /** Builds a fake update from the test event format (also used by the web playground). */
  public static ScriptEvent event(String chatId, JsonNode event, String type) {
    if (type.equals("callback")) {
      Message botMessage = new Message();
      botMessage.setMessageId(500);
      botMessage.setText(event.path("message_text").asText("…"));
      botMessage.setChat(chat(chatId));
      User bot = new User();
      bot.setId(1L);
      bot.setIsBot(true);
      bot.setFirstName("Bot");
      botMessage.setFrom(bot);
      CallbackQuery query = new CallbackQuery();
      query.setId("test-callback");
      query.setData(event.path("data").asText(""));
      query.setFrom(user(event.path("from")));
      query.setMessage(botMessage);
      return new ScriptEvent(ScriptEvent.Kind.CALLBACK, chatId,
          new TelegramMessageEntity(botMessage, query, null));
    }
    return new ScriptEvent(ScriptEvent.Kind.MESSAGE, chatId,
        new TelegramMessageEntity(message(chatId, event, 100), null, null));
  }

  static Message message(String chatId, JsonNode event, int id) {
    Message m = new Message();
    m.setMessageId(id);
    m.setDate((int) (System.currentTimeMillis() / 1000));
    m.setChat(chat(chatId));
    m.setFrom(user(event.path("from")));
    if (event.hasNonNull("text")) {
      m.setText(event.get("text").asText());
    }
    if (event.has("reply_to")) {
      m.setReplyToMessage(message(chatId, event.get("reply_to"), id - 1));
    }
    if (event.has("sticker")) {
      Sticker sticker = new Sticker();
      sticker.setFileId(event.path("sticker").path("file_id").asText("STICKER"));
      sticker.setEmoji(event.path("sticker").path("emoji").asText(""));
      sticker.setSetName(event.path("sticker").path("set_name").asText(""));
      m.setSticker(sticker);
    }
    if (event.has("dice")) {
      Dice dice = new Dice();
      dice.setEmoji(event.path("dice").path("emoji").asText("🎲"));
      dice.setValue(event.path("dice").path("value").asInt(1));
      m.setDice(dice);
    }
    if (event.hasNonNull("caption")) {
      m.setCaption(event.get("caption").asText());
    }
    if (event.has("document")) {
      JsonNode f = event.get("document");
      Document document = new Document();
      document.setFileId(f.path("file_id").asText("DOC"));
      document.setFileUniqueId(document.getFileId() + "-u");
      document.setFileName(f.hasNonNull("file_name") ? f.get("file_name").asText() : null);
      document.setMimeType(f.hasNonNull("mime_type") ? f.get("mime_type").asText() : null);
      document.setFileSize(f.path("file_size").asLong(1000));
      m.setDocument(document);
    }
    if (event.has("audio")) {
      JsonNode f = event.get("audio");
      Audio audio = new Audio();
      audio.setFileId(f.path("file_id").asText("AUDIO"));
      audio.setFileUniqueId(audio.getFileId() + "-u");
      audio.setFileName(f.hasNonNull("file_name") ? f.get("file_name").asText() : null);
      audio.setMimeType(f.path("mime_type").asText("audio/mpeg"));
      audio.setDuration(f.path("duration").asInt(10));
      audio.setFileSize(f.path("file_size").asLong(1000));
      m.setAudio(audio);
    }
    if (event.has("voice")) {
      JsonNode f = event.get("voice");
      Voice voice = new Voice();
      voice.setFileId(f.path("file_id").asText("VOICE"));
      voice.setFileUniqueId(voice.getFileId() + "-u");
      voice.setMimeType("audio/ogg");
      voice.setDuration(f.path("duration").asInt(3));
      voice.setFileSize(f.path("file_size").asLong(1000));
      m.setVoice(voice);
    }
    if (event.has("video")) {
      JsonNode f = event.get("video");
      Video video = new Video();
      video.setFileId(f.path("file_id").asText("VIDEO"));
      video.setFileUniqueId(video.getFileId() + "-u");
      video.setFileName(f.hasNonNull("file_name") ? f.get("file_name").asText() : null);
      video.setMimeType(f.path("mime_type").asText("video/mp4"));
      video.setDuration(f.path("duration").asInt(5));
      video.setWidth(640);
      video.setHeight(360);
      m.setVideo(video);
    }
    if (event.has("photo")) {
      PhotoSize photo = new PhotoSize();
      photo.setFileId(event.path("photo").path("file_id").asText("PHOTO"));
      photo.setFileUniqueId(photo.getFileId() + "-u");
      photo.setWidth(800);
      photo.setHeight(600);
      m.setPhoto(List.of(photo));
    }
    if (event.has("new_members")) {
      List<User> members = new ArrayList<>();
      event.get("new_members").forEach(u -> members.add(user(u)));
      m.setNewChatMembers(members);
    }
    return m;
  }

  private static Chat chat(String chatId) {
    Chat chat = new Chat();
    chat.setId(Long.parseLong(chatId));
    chat.setType(chatId.startsWith("-") ? "supergroup" : "private");
    chat.setTitle("Test chat");
    return chat;
  }

  private static User user(JsonNode node) {
    User user = new User();
    user.setId(node.path("id").asLong(1001));
    user.setFirstName(node.path("first_name").asText(node.path("firstName").asText("Тест")));
    if (node.hasNonNull("last_name")) {
      user.setLastName(node.get("last_name").asText());
    }
    if (node.hasNonNull("username")) {
      user.setUserName(node.get("username").asText());
    }
    user.setIsBot(false);
    return user;
  }

  /** Empty JSON object used for scheduled events. */
  private static final class JsonNodeEmpty {
    static final JsonNode INSTANCE = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance
        .objectNode();
  }
}
