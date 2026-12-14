package ru.holyway.botplatform.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.holyway.botplatform.config.BotProperties;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

/**
 * Any endpoint speaking the OpenAI chat completions protocol (OpenAI, OpenRouter, vLLM, Ollama,
 * LM Studio, most gateways). Configure AI_BASE_URL (".../v1"), AI_API_KEY and AI_MODEL.
 */
public class OpenAiCompatibleClient implements LlmClient {

  private static final ObjectMapper JSON = new ObjectMapper();

  private final BotProperties.Ai settings;
  private final HttpClient http = HttpClient.newBuilder()
      .connectTimeout(Duration.ofSeconds(20)).build();

  public OpenAiCompatibleClient(BotProperties.Ai settings) {
    this.settings = settings;
  }

  @Override
  public String complete(String system, List<Turn> conversation) throws Exception {
    return completeWithUsage(system, conversation).text();
  }

  @Override
  public Completion completeWithUsage(String system, List<Turn> conversation) throws Exception {
    ObjectNode body = JSON.createObjectNode();
    body.put("model", settings.model());
    body.put("max_tokens", settings.maxOutputTokens());
    if (settings.jsonMode()) {
      body.putObject("response_format").put("type", "json_object");
    }
    if (settings.baseUrl().contains("openrouter.ai")) {
      body.putObject("usage").put("include", true); // OpenRouter: report the cost too
    }
    ArrayNode messages = body.putArray("messages");
    messages.addObject().put("role", "system").put("content", system);
    for (Turn turn : conversation) {
      messages.addObject().put("role", turn.role()).put("content", turn.content());
    }
    String url = settings.baseUrl().replaceAll("/+$", "") + "/chat/completions";
    HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url))
        .timeout(settings.requestTimeout())
        .header("Content-Type", "application/json")
        .header("X-Title", "Telegram bot script agent")
        .POST(HttpRequest.BodyPublishers.ofString(body.toString()));
    if (!settings.apiKey().isBlank()) {
      request.header("Authorization", "Bearer " + settings.apiKey());
    }
    HttpResponse<String> response = http.send(request.build(),
        HttpResponse.BodyHandlers.ofString());
    if (response.statusCode() / 100 != 2) {
      throw new IllegalStateException("LLM HTTP " + response.statusCode() + ": "
          + abbreviate(response.body()));
    }
    JsonNode root = JSON.readTree(response.body());
    JsonNode choice = root.path("choices").path(0);
    String content = choice.path("message").path("content").asText(null);
    if (content == null || content.isBlank()) {
      throw new IllegalStateException("LLM returned no content: " + abbreviate(response.body()));
    }
    JsonNode usage = root.path("usage");
    return new Completion(content, new Usage(usage.path("prompt_tokens").asLong(0),
        usage.path("completion_tokens").asLong(0), usage.path("cost").asDouble(0)));
  }

  private static String abbreviate(String text) {
    return text == null ? "" : text.length() > 500 ? text.substring(0, 500) + "…" : text;
  }

  @Override
  public String describe() {
    return "openai-compatible " + settings.model();
  }
}
