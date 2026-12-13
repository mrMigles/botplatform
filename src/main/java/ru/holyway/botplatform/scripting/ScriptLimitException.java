package ru.holyway.botplatform.scripting;

/** Thrown when a script exceeds a platform limit (actions, time, size...). */
public class ScriptLimitException extends RuntimeException {

  public ScriptLimitException(String message) {
    super(message);
  }
}
