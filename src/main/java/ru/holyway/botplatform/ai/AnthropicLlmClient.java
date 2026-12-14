package ru.holyway.botplatform.ai;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.ThinkingConfigAdaptive;
import ru.holyway.botplatform.config.BotProperties;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Claude through the official Anthropic Java SDK (AI_PROVIDER=anthropic). Defaults to Claude
 * Opus 5.5 with adaptive thinking and high effort - code generation benefits from it. Refusals
 * are retried on a fallback model server side.
 */
public class AnthropicLlmClient implements LlmClient {

  public static final String DEFAULT_MODEL = "claude-opus-5-5";

  private final AnthropicClient client;
  private final String model;
  private final long maxTokens;

  public AnthropicLlmClient(BotProperties.Ai settings) {
    AnthropicOkHttpClient.Builder builder = AnthropicOkHttpClient.builder()
        .timeout(settings.requestTimeout());
    if (!settings.apiKey().isBlank()) {
      builder.apiKey(settings.apiKey());
    } else {
      builder.fromEnv();
    }
    if (!settings.baseUrl().isBlank()) {
      builder.baseUrl(settings.baseUrl());
    }
    this.client = builder.build();
    this.model = settings.model().isBlank() ? DEFAULT_MODEL : settings.model();
    this.maxTokens = Math.max(settings.maxOutputTokens(), 16000);
  }

  @Override
  public String complete(String system, List<Turn> conversation) {
    return completeWithUsage(system, conversation).text();
  }

  @Override
  public Completion completeWithUsage(String system, List<Turn> conversation) {
    MessageCreateParams.Builder params = MessageCreateParams.builder()
        .model(model)
        .maxTokens(maxTokens)
        .system(system)
        .thinking(ThinkingConfigAdaptive.builder().build())
        .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.HIGH).build())
        .putAdditionalHeader("anthropic-beta", "server-side-fallback-2026-07-01")
        .putAdditionalBodyProperty("fallbacks", JsonValue.from("default"));
    for (Turn turn : conversation) {
      if ("assistant".equals(turn.role())) {
        params.addAssistantMessage(turn.content());
      } else {
        params.addUserMessage(turn.content());
      }
    }
    Message response = client.messages().create(params.build());
    if (response.stopReason().isPresent()
        && response.stopReason().get().equals(StopReason.REFUSAL)) {
      throw new IllegalStateException("Модель отказалась выполнять запрос");
    }
    String text = response.content().stream()
        .flatMap(block -> block.text().stream())
        .map(t -> t.text())
        .collect(Collectors.joining());
    return new Completion(text, new Usage(response.usage().inputTokens(),
        response.usage().outputTokens(), 0));
  }

  @Override
  public String describe() {
    return "anthropic " + model;
  }
}
