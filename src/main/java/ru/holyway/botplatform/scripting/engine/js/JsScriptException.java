package ru.holyway.botplatform.scripting.engine.js;

/** An error thrown by script code, with the line of the script source when known. */
public class JsScriptException extends RuntimeException {

  public JsScriptException(String message, Throwable cause) {
    super(message, cause);
  }
}
