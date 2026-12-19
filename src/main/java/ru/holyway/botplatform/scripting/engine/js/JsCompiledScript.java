package ru.holyway.botplatform.scripting.engine.js;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.graalvm.polyglot.Source;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Message;
import ru.holyway.botplatform.scripting.ScriptServices;
import ru.holyway.botplatform.scripting.engine.CompiledScript;
import ru.holyway.botplatform.scripting.engine.HandleResult;
import ru.holyway.botplatform.scripting.engine.ScheduleSpec;
import ru.holyway.botplatform.scripting.engine.ScriptEvent;
import ru.holyway.botplatform.storage.ScriptRecord;
import ru.holyway.botplatform.telegram.TelegramMessageEntity;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

public class JsCompiledScript implements CompiledScript {

  static final ObjectMapper MAPPER = new ObjectMapper()
      .setSerializationInclusion(JsonInclude.Include.NON_NULL)
      .disable(SerializationFeature.FAIL_ON_EMPTY_BEANS);
  private static final Set<String> MESSAGE_KINDS = Set.of("message", "text", "command", "sticker",
      "dice", "join", "leave", "file");

  private final JsScriptEngine engine;
  private final Source source;
  private final List<JsHost.Registration> registrations;
  private final List<ScheduleSpec> schedules;
  private final int order;
  private final Set<String> kinds;
  private final List<String> callbackPrefixes;

  JsCompiledScript(JsScriptEngine engine, Source source, List<JsHost.Registration> registrations,
                   List<ScheduleSpec> schedules, int order) {
    this.engine = engine;
    this.source = source;
    this.registrations = List.copyOf(registrations);
    this.schedules = List.copyOf(schedules);
    this.order = order;
    this.kinds = registrations.stream().map(JsHost.Registration::kind).collect(Collectors.toSet());
    this.callbackPrefixes = registrations.stream().filter(r -> r.kind().equals("callback"))
        .map(JsHost.Registration::detail).toList();
  }

  public List<JsHost.Registration> registrations() {
    return registrations;
  }

  @Override
  public int order() {
    return order;
  }

  @Override
  public boolean enabledInSource() {
    return true;
  }

  @Override
  public List<ScheduleSpec> schedules() {
    return schedules;
  }

  /** Cheap Java side checks so most messages never create a sandbox context. */
  public boolean mayHandle(ScriptEvent event) {
    TelegramMessageEntity entity = event.entity();
    if (event.kind() == ScriptEvent.Kind.CALLBACK) {
      String data = entity.getCallbackQuery() == null ? null : entity.getCallbackQuery().getData();
      return data != null && callbackPrefixes.stream().anyMatch(data::startsWith);
    }
    if (kinds.stream().noneMatch(MESSAGE_KINDS::contains)) {
      return false;
    }
    if (kinds.contains("message")) {
      return true;
    }
    Message m = entity.getMessage();
    String text = m.getText();
    boolean hasText = text != null && !text.isEmpty();
    return (kinds.contains("text") && hasText)
        || (kinds.contains("command") && hasText && text.startsWith("/"))
        || (kinds.contains("sticker") && m.hasSticker())
        || (kinds.contains("dice") && m.getDice() != null)
        || (kinds.contains("join") && m.getNewChatMembers() != null && !m.getNewChatMembers().isEmpty())
        || (kinds.contains("leave") && m.getLeftChatMember() != null)
        || (kinds.contains("file") && hasFile(m));
  }

  static boolean hasFile(Message m) {
    return m.hasDocument() || m.hasAudio() || m.hasVoice() || m.hasVideo() || m.hasVideoNote()
        || m.hasAnimation() || m.hasPhoto();
  }

  @Override
  public HandleResult handle(ScriptEvent event, ScriptServices services, ScriptRecord record) {
    if (!mayHandle(event)) {
      return HandleResult.SKIPPED;
    }
    return run(event, services, record, new TelegramChatGateway(event.entity().getSender(), engine.mediaConverter()),
        (method, url, headers, body) -> services.http().execute(method, url, headers, body)).result();
  }

  /** Result of one sandbox run, with the script's log lines (used by the AI test harness). */
  public record Run(HandleResult result, List<String> logs) {
  }

  public Run run(ScriptEvent event, ScriptServices services, ScriptRecord record,
                 ChatGateway gateway, JsHost.HttpExecutor http) {
    TelegramMessageEntity entity = event.entity();
    CallbackQuery query = entity.getCallbackQuery();
    JsHost host = new JsHost(services, http, gateway, event.chatId(), record.ownerId(),
        eventJson(event), engine.botUsername(), query == null ? null : query.getId(),
        entity::markCallbackAnswered, engine.defaultZone());
    try {
      String outcome = engine.execute(host, source,
          api -> api.getMember("dispatch").execute(host.eventJson()).asString());
      HandleResult result = switch (outcome) {
        case "stop" -> HandleResult.STOP;
        case "continue" -> HandleResult.CONTINUE;
        default -> HandleResult.SKIPPED;
      };
      return new Run(result, host.logs());
    } catch (RuntimeException e) {
      throw withLogs(e, host);
    }
  }

  @Override
  public void runSchedule(int index, ScriptEvent event, ScriptServices services,
                          ScriptRecord record) {
    runSchedule(index, event, services, record,
        new TelegramChatGateway(event.entity().getSender(), engine.mediaConverter()),
        (method, url, headers, body) -> services.http().execute(method, url, headers, body));
  }

  public List<String> runSchedule(int index, ScriptEvent event, ScriptServices services,
                                  ScriptRecord record, ChatGateway gateway,
                                  JsHost.HttpExecutor http) {
    JsHost host = new JsHost(services, http, gateway, event.chatId(), record.ownerId(),
        "{\"kind\":\"schedule\"}", engine.botUsername(), null, null, engine.defaultZone());
    try {
      engine.execute(host, source, api -> api.getMember("schedule").execute(index));
      return host.logs();
    } catch (RuntimeException e) {
      throw withLogs(e, host);
    }
  }

  private static RuntimeException withLogs(RuntimeException e, JsHost host) {
    if (host.logs().isEmpty()) {
      return e;
    }
    String logs = String.join("\n", host.logs());
    return new JsScriptException(e.getMessage() + "\nlog:\n" + logs, e);
  }

  String eventJson(ScriptEvent event) {
    ObjectNode node = MAPPER.createObjectNode();
    node.put("bot", engine.botUsername());
    TelegramMessageEntity entity = event.entity();
    switch (event.kind()) {
      case CALLBACK -> {
        node.put("kind", "callback");
        node.set("callback", MAPPER.valueToTree(entity.getCallbackQuery()));
      }
      case MESSAGE -> {
        node.put("kind", "message");
        node.set("message", MAPPER.valueToTree(entity.getMessage()));
      }
      default -> node.put("kind", "schedule");
    }
    return node.toString();
  }
}
