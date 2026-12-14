package ru.holyway.botplatform.scripting.engine;

public class ScriptCompileException extends Exception {

  public ScriptCompileException(String message) {
    super(message);
  }

  public ScriptCompileException(String message, Throwable cause) {
    super(message, cause);
  }
}
