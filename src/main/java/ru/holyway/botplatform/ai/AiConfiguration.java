package ru.holyway.botplatform.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.holyway.botplatform.command.ScriptViews;
import ru.holyway.botplatform.config.BotConfiguration.CommandPlugin;
import ru.holyway.botplatform.config.BotProperties;
import ru.holyway.botplatform.runtime.PermissionService;
import ru.holyway.botplatform.runtime.ScriptRuntime;
import ru.holyway.botplatform.scripting.engine.js.JsScriptEngine;
import ru.holyway.botplatform.stats.StatsCollector;
import ru.holyway.botplatform.storage.AiRequestStore;
import ru.holyway.botplatform.storage.SecretStore;

@Configuration
public class AiConfiguration {

  private static final Logger LOGGER = LoggerFactory.getLogger(AiConfiguration.class);

  /** Null when no provider is configured: /ai then explains how to configure it. */
  static LlmClient llmClient(BotProperties.Ai ai) {
    if ("anthropic".equalsIgnoreCase(ai.provider())) {
      boolean hasKey = !ai.apiKey().isBlank() || System.getenv("ANTHROPIC_API_KEY") != null
          || System.getenv("ANTHROPIC_AUTH_TOKEN") != null;
      if (hasKey) {
        return new AnthropicLlmClient(ai);
      }
      LOGGER.warn("AI_PROVIDER=anthropic but no AI_API_KEY / ANTHROPIC_API_KEY, /ai is disabled");
      return null;
    }
    return ai.configured() ? new OpenAiCompatibleClient(ai) : null;
  }

  @Bean(destroyMethod = "shutdown")
  public AiAgentService aiAgentService(JsScriptEngine engine, ScriptRuntime runtime,
                                       AiRequestStore requests, SecretStore secrets,
                                       PermissionService permissions, StatsCollector stats,
                                       ScriptViews views, BotProperties properties) {
    LlmClient llm = llmClient(properties.ai());
    LOGGER.info("AI agent: {}", llm == null ? "not configured" : llm.describe());
    return new AiAgentService(llm, engine, runtime, requests, secrets, permissions, stats, views,
        properties);
  }

  @Bean
  public CommandPlugin aiCommandPlugin(AiAgentService agent, BotProperties properties,
                                       PermissionService permissions) {
    BotProperties.Ai ai = properties.ai();
    LlmClient client = ai.max().model().isBlank() ? null : llmClient(ai.forMax());
    return router -> router.register(agent).register(new AiMaxCommand(permissions, client, agent));
  }
}
