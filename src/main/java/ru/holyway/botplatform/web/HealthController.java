package ru.holyway.botplatform.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.holyway.botplatform.BotLifecycle;

import java.util.Map;

/** Liveness for the orchestrator; the role tells which instance polls Telegram. */
@RestController
public class HealthController {

  private final BotLifecycle lifecycle;

  public HealthController(BotLifecycle lifecycle) {
    this.lifecycle = lifecycle;
  }

  @GetMapping("/status")
  public Map<String, Object> status() {
    return Map.of("status", "UP", "instance", lifecycle.instance(),
        "role", lifecycle.isLeader() ? "leader" : "standby");
  }
}
