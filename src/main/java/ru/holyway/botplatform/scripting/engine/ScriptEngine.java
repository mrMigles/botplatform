package ru.holyway.botplatform.scripting.engine;

import ru.holyway.botplatform.storage.ScriptRecord;

/** A scripting language (v1 Groovy DSL, v2 JavaScript). */
public interface ScriptEngine {

  /** Matches {@link ScriptRecord#engine()}. */
  String id();

  /**
   * @param strict {@code false} only for scripts loaded from storage that were accepted by an
   *               older, weaker validator; the result is flagged {@link CompiledScript#legacyUnsafe()}
   */
  CompiledScript compile(ScriptRecord record, boolean strict) throws ScriptCompileException;
}
