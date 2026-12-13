package ru.holyway.botplatform.scripting.engine;

public enum HandleResult {
  /** The script did not match the event. */
  SKIPPED,
  /** Executed, other scripts may handle the event as well. */
  CONTINUE,
  /** Executed and stops the chain (default for v1 scripts). */
  STOP
}
