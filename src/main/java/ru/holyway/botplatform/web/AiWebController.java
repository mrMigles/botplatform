package ru.holyway.botplatform.web;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.holyway.botplatform.ai.AiAgentService;
import ru.holyway.botplatform.storage.ChatInfo;
import ru.holyway.botplatform.storage.ChatInfoStore;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * AI in the web editor: generate a feature, change the current script or auto-fix it. The
 * result goes to the editor for review; nothing is installed without the user's save.
 */
@RestController
public class AiWebController {

  private static final Set<String> MODES = Set.of("new", "edit", "fix");

  public record AiRequestBody(String mode, String prompt, String engine, String source,
                              String problem) {
  }

  private final AiAgentService agent;
  private final WebAccess access;
  private final ChatInfoStore chats;

  public AiWebController(AiAgentService agent, WebAccess access, ChatInfoStore chats) {
    this.agent = agent;
    this.access = access;
    this.chats = chats;
  }

  @PostMapping("/api/chats/{chatId}/ai")
  public ResponseEntity<Map<String, Object>> generate(
      @RequestAttribute(WebUser.ATTRIBUTE) WebUser user, @PathVariable String chatId,
      @RequestBody AiRequestBody body) throws Exception {
    if (!access.canView(user, chatId)) {
      return ResponseEntity.status(HttpStatus.FORBIDDEN)
          .body(Map.of("error", "Нет доступа к этому чату"));
    }
    String mode = MODES.contains(body.mode()) ? body.mode() : "new";
    if ("new".equals(mode) && (body.prompt() == null || body.prompt().isBlank())) {
      return ResponseEntity.badRequest().body(Map.of("error", "Опишите, что должен делать бот"));
    }
    String title = chats.find(chatId).map(ChatInfo::displayName).orElse(null);
    AiAgentService.Generation generation;
    try {
      generation = agent.generateForWeb(chatId, title, user.id(), user.name(), mode,
          body.prompt(), body.engine(), body.source(), body.problem());
    } catch (AiAgentService.Refused e) {
      return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of("error", e.getMessage()));
    }
    AiAgentService.Attempt attempt = generation.attempt();
    Map<String, Object> result = new LinkedHashMap<>();
    result.put("ok", generation.ok());
    result.put("iterations", generation.iterations());
    if (attempt != null) {
      result.put("feature", attempt.feature());
      result.put("summary", attempt.summary());
      result.put("error", attempt.error());
      result.put("scripts", attempt.units().stream().map(u -> Map.of(
          "name", u.record().name() == null ? "" : u.record().name(),
          "code", u.record().source())).toList());
      result.put("tests", attempt.results().stream().map(r -> Map.of(
          "name", r.name(), "passed", r.passed(), "details", r.details())).toList());
    } else {
      result.put("scripts", List.of());
      result.put("tests", List.of());
    }
    return ResponseEntity.ok(result);
  }
}
