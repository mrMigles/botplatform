package ru.holyway.botplatform.scripting.engine.groovy;

import groovy.lang.Binding;
import groovy.lang.GroovyClassLoader;
import groovy.lang.GroovyShell;
import org.codehaus.groovy.control.CompilerConfiguration;
import org.codehaus.groovy.control.MultipleCompilationErrorsException;
import org.codehaus.groovy.control.customizers.ImportCustomizer;
import org.codehaus.groovy.control.customizers.SecureASTCustomizer;
import org.telegram.telegrambots.meta.api.methods.ParseMode;
import ru.holyway.botplatform.scripting.DefaultShellRules;
import ru.holyway.botplatform.scripting.MethodsBlacklistExpressionChecker;
import ru.holyway.botplatform.scripting.Script;
import ru.holyway.botplatform.scripting.ScriptContext;
import ru.holyway.botplatform.scripting.TelegramScriptEntity;
import ru.holyway.botplatform.scripting.engine.CompiledScript;
import ru.holyway.botplatform.scripting.engine.ScriptCompileException;
import ru.holyway.botplatform.scripting.engine.ScriptEngine;
import ru.holyway.botplatform.scripting.entity.*;
import ru.holyway.botplatform.scripting.util.*;
import ru.holyway.botplatform.storage.ScriptRecord;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * v1: the Groovy DSL ({@code script().when(...).then(...)}). Groovy code runs only once, at
 * compile time, to build a tree of Java predicates/consumers; executions never run Groovy.
 */
public class GroovyDslEngine implements ScriptEngine {

  public static final String PREFIX = "script(";

  @Override
  public String id() {
    return ScriptRecord.ENGINE_GROOVY;
  }

  @Override
  public CompiledScript compile(ScriptRecord record, boolean strict)
      throws ScriptCompileException {
    return new GroovyCompiledScript(compileScript(record.source(), record.ownerId(), strict),
        !strict);
  }

  /** Compiles DSL source into a {@link Script}. */
  public Script compileScript(String source, long ownerId, boolean strict)
      throws ScriptCompileException {
    // legacy compatibility: '$' never meant GString interpolation in scripts
    String text = "return " + source.replace("$", "\\$");
    Set<String> declared;
    try {
      declared = DslSecurity.precheck(text);
    } catch (DslSecurity.DslViolation e) {
      throw new ScriptCompileException(e.getMessage(), e);
    } catch (MultipleCompilationErrorsException e) {
      throw new ScriptCompileException(firstLine(e.getMessage()), e);
    }
    CompilerConfiguration configuration = configuration(strict, declared);
    // fresh binding and class loader per compilation: a script can not poison the binding of
    // the next one, and generated classes are garbage collected (no metaspace leak)
    try (GroovyClassLoader loader = new GroovyClassLoader(getClass().getClassLoader(),
        configuration)) {
      GroovyShell shell = new GroovyShell(loader, new Binding(bindings()), configuration);
      Object result = shell.parse(text).run();
      if (!(result instanceof Script script)) {
        throw new ScriptCompileException("Скрипт должен начинаться с script()...");
      }
      script.owner(ownerId);
      script.setStringScript(source);
      return script;
    } catch (ScriptCompileException e) {
      throw e;
    } catch (MultipleCompilationErrorsException e) {
      throw new ScriptCompileException(describe(e), e);
    } catch (IOException e) {
      throw new ScriptCompileException(e.getMessage(), e);
    } catch (RuntimeException | StackOverflowError e) {
      throw new ScriptCompileException(e.getClass().getSimpleName() + ": " + e.getMessage(), e);
    }
  }

  static Map<String, Object> bindings() {
    Map<String, Object> mapping = new HashMap<>();
    mapping.put("message", new MessageScriptEntity());
    mapping.put("forward", new ForwardScriptEntity());
    mapping.put("reply", new ReplyScriptEntity());
    mapping.put("ctx", new ScriptContext());
    mapping.put("telegram", new TelegramScriptEntity());
    mapping.put("map", new ContextChatStorage());
    mapping.put("secret", new SecretChatStorage());
    mapping.put("text", new TextScriptEntity());
    mapping.put("user", new UserScriptEntity());
    mapping.put("sticker", new StickerEntity());
    mapping.put("request", new Request());
    mapping.put("chat", new ChatTelegramEntity(null));
    return mapping;
  }

  private static CompilerConfiguration configuration(boolean strict, Set<String> declared) {
    List<String> allowedImports = DefaultShellRules.importsWhitelist;
    SecureASTCustomizer secure = new SecureASTCustomizer();
    secure.setClosuresAllowed(false);
    secure.setMethodDefinitionAllowed(false);
    secure.setPackageAllowed(false);
    secure.setIndirectImportCheckEnabled(true);
    secure.setAllowedImports(allowedImports);
    secure.setAllowedStarImports(DefaultShellRules.starImportsWhitelist);
    secure.setDisallowedStatements(DefaultShellRules.statementsBlacklist);
    secure.setDisallowedReceivers(DefaultShellRules.receiversBlackList);
    secure.addExpressionCheckers(new MethodsBlacklistExpressionChecker(
        DefaultShellRules.methodsBlacklist));
    if (strict) {
      secure.addExpressionCheckers(DslSecurity.checker(declared));
    }
    ImportCustomizer imports = new ImportCustomizer()
        .addStaticStars(
            Script.class.getName(),
            Time.class.getName(),
            TextJoiner.class.getName(),
            Request.class.getName(),
            ArrayEntity.class.getName(),
            ConditionHandler.class.getName(),
            TernaryHandler.class.getName(),
            ChatTelegramEntity.class.getName(),
            TimePredicate.class.getName(),
            InTimePredicate.class.getName(),
            HistoryMessageEntity.class.getName(),
            LoopHandler.class.getName(),
            MessageBuilder.class.getName(),
            VariableEntity.class.getName(),
            NumberOperations.class.getName(),
            ParseMode.class.getName())
        .addImports(allowedImports.toArray(new String[0]))
        .addStarImports(DefaultShellRules.starImportsWhiteArray);
    CompilerConfiguration configuration = new CompilerConfiguration();
    configuration.setDisabledGlobalASTTransformations(Set.of(
        "groovy.grape.GrabAnnotationTransformation"));
    configuration.addCompilationCustomizers(secure, imports);
    return configuration;
  }

  /** Extracts the human relevant part of a Groovy compilation error. */
  static String describe(MultipleCompilationErrorsException e) {
    Throwable cause = e;
    while (cause != null) {
      if (cause instanceof DslSecurity.DslViolation) {
        return cause.getMessage();
      }
      cause = cause.getCause();
    }
    String message = e.getMessage();
    int violation = message.indexOf("DslViolation: ");
    if (violation >= 0) {
      return firstLine(message.substring(violation + "DslViolation: ".length()));
    }
    String cleaned = message.replace("startup failed:", "").trim();
    return cleaned.length() > 600 ? cleaned.substring(0, 600) + "..." : cleaned;
  }

  private static String firstLine(String message) {
    String cleaned = message.replace("startup failed:", "").trim();
    int newLine = cleaned.indexOf('\n');
    return newLine > 0 ? cleaned.substring(0, newLine) : cleaned;
  }
}
