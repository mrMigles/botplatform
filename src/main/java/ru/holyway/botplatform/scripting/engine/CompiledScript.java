package ru.holyway.botplatform.scripting.engine;

import ru.holyway.botplatform.scripting.ScriptServices;
import ru.holyway.botplatform.storage.ScriptRecord;

import java.util.List;

public interface CompiledScript {

  /** Lower runs first. */
  int order();

  /** v1 {@code .enabled(false)}; the persisted flag is checked separately. */
  boolean enabledInSource();

  List<ScheduleSpec> schedules();

  HandleResult handle(ScriptEvent event, ScriptServices services, ScriptRecord record)
      throws Exception;

  void runSchedule(int index, ScriptEvent event, ScriptServices services, ScriptRecord record)
      throws Exception;

  /** Compiled with the legacy (bypassable) validator; needs a human review. */
  default boolean legacyUnsafe() {
    return false;
  }
}
