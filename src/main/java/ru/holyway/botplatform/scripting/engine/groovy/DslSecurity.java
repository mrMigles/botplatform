package ru.holyway.botplatform.scripting.engine.groovy;

import org.codehaus.groovy.ast.AnnotatedNode;
import org.codehaus.groovy.ast.ClassCodeVisitorSupport;
import org.codehaus.groovy.ast.ClassNode;
import org.codehaus.groovy.ast.ImportNode;
import org.codehaus.groovy.ast.ModuleNode;
import org.codehaus.groovy.ast.expr.ArrayExpression;
import org.codehaus.groovy.ast.expr.AttributeExpression;
import org.codehaus.groovy.ast.expr.BinaryExpression;
import org.codehaus.groovy.ast.expr.CastExpression;
import org.codehaus.groovy.ast.expr.ClosureExpression;
import org.codehaus.groovy.ast.expr.ConstructorCallExpression;
import org.codehaus.groovy.ast.expr.DeclarationExpression;
import org.codehaus.groovy.ast.expr.Expression;
import org.codehaus.groovy.ast.expr.MethodCallExpression;
import org.codehaus.groovy.ast.expr.MethodPointerExpression;
import org.codehaus.groovy.ast.expr.PropertyExpression;
import org.codehaus.groovy.ast.expr.StaticMethodCallExpression;
import org.codehaus.groovy.ast.expr.VariableExpression;
import org.codehaus.groovy.control.CompilationUnit;
import org.codehaus.groovy.control.CompilerConfiguration;
import org.codehaus.groovy.control.Phases;
import org.codehaus.groovy.control.SourceUnit;
import org.codehaus.groovy.control.customizers.SecureASTCustomizer;
import org.codehaus.groovy.syntax.Types;
import org.telegram.telegrambots.meta.api.methods.ParseMode;
import ru.holyway.botplatform.scripting.Script;
import ru.holyway.botplatform.scripting.ScriptContext;
import ru.holyway.botplatform.scripting.TelegramScriptEntity;
import ru.holyway.botplatform.scripting.entity.*;
import ru.holyway.botplatform.scripting.util.*;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Allow-list validation of v1 scripts.
 *
 * <p>The legacy validator was a deny-list over a dynamically typed language and could be
 * bypassed trivially ({@code "cmd".execute()}, {@code message.class.classLoader...},
 * {@code "file:///etc/passwd".toURL().text}, {@code @ASTTest}). A v1 script only needs to
 * <em>compose</em> DSL objects, so everything that is not a known DSL method, property or
 * variable is rejected.
 */
public final class DslSecurity {

  /** Top level variables provided by the binding. */
  public static final Set<String> BINDING_VARIABLES = Set.of("message", "forward", "reply", "ctx",
      "telegram", "map", "secret", "text", "user", "sticker", "request", "chat");

  static final List<Class<?>> DSL_CLASSES = List.of(Script.class, MessageScriptEntity.class,
      ForwardScriptEntity.class, ReplyScriptEntity.class, TelegramScriptEntity.class,
      ContextChatStorage.class, SecretChatStorage.class, TextScriptEntity.class,
      UserScriptEntity.class, StickerEntity.class, Request.class, ChatTelegramEntity.class,
      TextJoiner.class, Time.class, ArrayEntity.class, ConditionHandler.class,
      TernaryHandler.class, TimePredicate.class, InTimePredicate.class,
      HistoryMessageEntity.class, LoopHandler.class, MessageBuilder.class, VariableEntity.class,
      NumberOperations.class, AbstractText.class, AbstractText.Text.class, AbstractNumber.class,
      AbstractNumber.SNumber.class, AbstractTelegramEntity.class, CallbackScriptEntity.class);

  /** Internal runtime methods that are public for Java reasons but must not be called. */
  private static final Set<String> DENIED_NAMES = Set.of("execute", "check", "cancel",
      "setTrigger", "setStringScript", "getStringScript", "getPredicates", "apply", "accept",
      "test", "entity", "getTrigger", "trigger", "sender", "services", "withServices",
      "hasServices", "checkChatAccess", "checkOwnChatAdmin", "sentId", "messageEntity", "getClass", "class", "metaClass",
      "getMetaClass", "setMetaClass", "invokeMethod", "getProperty", "setProperty",
      "classLoader", "binding", "evaluate", "run", "getDelay", "predicates", "stringScript");

  private static final Set<String> SAFE_JDK_METHODS = Set.of(
      // java.util.function composition used by the DSL
      "and", "or", "negate", "andThen", "compose",
      // harmless String / Number helpers
      "toUpperCase", "toLowerCase", "trim", "strip", "length", "substring", "contains",
      "startsWith", "endsWith", "isEmpty", "isBlank", "equalsIgnoreCase", "equals", "toString",
      "intValue", "longValue", "doubleValue", "indexOf", "lastIndexOf", "charAt", "concat",
      // pure helpers the old blacklist allowed (Math.*, GDK conversions, collections)
      "abs", "max", "min", "floor", "ceil", "sqrt", "signum", "format", "join", "toInteger",
      "toLong", "toDouble", "toBigDecimal", "isNumber", "isInteger", "first", "keySet",
      "containsKey", "plus", "minus", "div");

  public static final Set<String> ALLOWED_METHODS;
  /** Methods declared by the DSL itself (not inherited from java.*). */
  private static final Set<String> DSL_METHOD_NAMES;
  private static final Set<String> PLAIN_VALUE = Set.of("toString", "hashCode", "value",
      "getValue", "apply");
  public static final Set<String> ALLOWED_PROPERTIES;

  static {
    Set<String> methods = new HashSet<>(SAFE_JDK_METHODS);
    Set<String> properties = new HashSet<>(Set.of("message", "script", "telegram", "reply",
        ParseMode.HTML, ParseMode.MARKDOWN, ParseMode.MARKDOWNV2, "HTML", "MARKDOWN",
        "MARKDOWNV2"));
    for (Class<?> type : DSL_CLASSES) {
      for (Method m : type.getMethods()) {
        if (m.getDeclaringClass() == Object.class || m.isSynthetic()) {
          continue;
        }
        if (m.getDeclaringClass().getName().startsWith("java.")
            && !SAFE_JDK_METHODS.contains(m.getName())) {
          continue;
        }
        methods.add(m.getName());
        if (m.getParameterCount() == 0 && m.getName().startsWith("get") && m.getName().length() > 3) {
          properties.add(Character.toLowerCase(m.getName().charAt(3)) + m.getName().substring(4));
        }
      }
      for (Field f : type.getFields()) {
        if (Modifier.isPublic(f.getModifiers())) {
          properties.add(f.getName());
        }
      }
    }
    for (Field f : ScriptContext.class.getFields()) {
      properties.add(f.getName());
    }
    methods.removeAll(DENIED_NAMES);
    properties.removeAll(DENIED_NAMES);
    Set<String> dslNames = new HashSet<>();
    for (Class<?> type : DSL_CLASSES) {
      for (Method m : type.getMethods()) {
        if (!m.getDeclaringClass().getName().startsWith("java.")) {
          dslNames.add(m.getName());
        }
      }
    }
    DSL_METHOD_NAMES = Set.copyOf(dslNames);
    ALLOWED_METHODS = Set.copyOf(methods);
    ALLOWED_PROPERTIES = Set.copyOf(properties);
  }

  private static final Set<Integer> ALLOWED_BINARY_OPERATIONS = Set.of(Types.EQUAL,
      Types.COMPARE_EQUAL, Types.COMPARE_NOT_EQUAL, Types.COMPARE_LESS_THAN,
      Types.COMPARE_LESS_THAN_EQUAL, Types.COMPARE_GREATER_THAN,
      Types.COMPARE_GREATER_THAN_EQUAL, Types.LOGICAL_AND, Types.LOGICAL_OR, Types.PLUS,
      Types.MINUS, Types.DIVIDE);

  private static final Set<String> ALLOWED_CASTS = Set.of("java.lang.String", "java.lang.Integer",
      "java.lang.Long", "java.lang.Double", "java.lang.Boolean", "int", "long", "double",
      "boolean", "java.lang.Object");

  private DslSecurity() {
  }

  /** Raised for any rejected construction; the message is shown to the chat. */
  public static final class DslViolation extends SecurityException {
    public DslViolation(String message) {
      super(message);
    }
  }

  /**
   * Parses the source without running any AST transformation and rejects annotations
   * (e.g. {@code @ASTTest} executes arbitrary code during compilation, before any other check)
   * and class or method declarations. Returns names of variables declared by the script.
   */
  public static Set<String> precheck(String text) {
    CompilerConfiguration configuration = new CompilerConfiguration();
    configuration.setDisabledGlobalASTTransformations(Set.of(
        "groovy.grape.GrabAnnotationTransformation"));
    CompilationUnit unit = new CompilationUnit(configuration);
    SourceUnit source = unit.addSource("Precheck.groovy", text);
    unit.compile(Phases.CONVERSION);
    ModuleNode module = source.getAST();
    if (module.getClasses().size() > 1) {
      throw new DslViolation("Объявление классов в скриптах запрещено");
    }
    if (!module.getMethods().isEmpty()) {
      throw new DslViolation("Объявление методов в скриптах запрещено");
    }
    List<ImportNode> imports = new java.util.ArrayList<>(module.getImports());
    imports.addAll(module.getStarImports());
    imports.addAll(module.getStaticImports().values());
    imports.addAll(module.getStaticStarImports().values());
    for (ImportNode importNode : imports) {
      rejectAnnotations(importNode);
    }
    Set<String> declared = new HashSet<>();
    for (ClassNode classNode : module.getClasses()) {
      rejectAnnotations(classNode);
      new ClassCodeVisitorSupport() {
        @Override
        protected SourceUnit getSourceUnit() {
          return source;
        }

        @Override
        public void visitAnnotations(AnnotatedNode node) {
          rejectAnnotations(node);
        }

        @Override
        public void visitDeclarationExpression(DeclarationExpression expression) {
          rejectAnnotations(expression);
          if (expression.getLeftExpression() instanceof VariableExpression v) {
            declared.add(v.getName());
          }
          super.visitDeclarationExpression(expression);
        }
      }.visitClass(classNode);
    }
    return declared;
  }

  private static void rejectAnnotations(AnnotatedNode node) {
    if (node != null && !node.getAnnotations().isEmpty()) {
      throw new DslViolation("Аннотации в скриптах запрещены: @"
          + node.getAnnotations().get(0).getClassNode().getNameWithoutPackage());
    }
  }

  /** The allow-list checker, created per compilation because it knows the declared variables. */
  public static SecureASTCustomizer.ExpressionChecker checker(Set<String> declaredVariables) {
    return expression -> {
      check(expression, declaredVariables);
      return true;
    };
  }

  static void check(Expression expression, Set<String> declared) {
    if (expression instanceof org.codehaus.groovy.ast.expr.GStringExpression gstring) {
      // SecureASTCustomizer does not look inside "${...}": check every embedded expression
      DeepChecker deep = new DeepChecker(declared);
      gstring.getValues().forEach(value -> value.visit(deep));
      return;
    }
    if (expression instanceof ClosureExpression) {
      throw new DslViolation("Замыкания и лямбды запрещены");
    }
    if (expression instanceof MethodPointerExpression) {
      throw new DslViolation("Ссылки на методы (.& и ::) запрещены");
    }
    if (expression instanceof ConstructorCallExpression c) {
      throw new DslViolation("Создание объектов через new запрещено: " + c.getType().getName());
    }
    if (expression instanceof ArrayExpression) {
      throw new DslViolation("Массивы запрещены");
    }
    if (expression instanceof AttributeExpression) {
      throw new DslViolation("Прямой доступ к полям (.@) запрещён");
    }
    if (expression instanceof MethodCallExpression call) {
      String name = call.getMethodAsString();
      if (name == null || !ALLOWED_METHODS.contains(name)) {
        throw new DslViolation("Метод не разрешён: " + (name == null ? "<динамический>" : name));
      }
      checkCompileTimeCost(call, name);
    } else if (expression instanceof StaticMethodCallExpression call) {
      if (!ALLOWED_METHODS.contains(call.getMethod())) {
        throw new DslViolation("Метод не разрешён: " + call.getMethod());
      }
    } else if (expression instanceof PropertyExpression property) {
      String name = property.getPropertyAsString();
      if (name == null || !ALLOWED_PROPERTIES.contains(name)) {
        throw new DslViolation("Свойство не разрешено: " + (name == null ? "<динамическое>" : name));
      }
    } else if (expression instanceof VariableExpression variable) {
      String name = variable.getName();
      if (!"this".equals(name) && !BINDING_VARIABLES.contains(name) && !declared.contains(name)) {
        throw new DslViolation("Неизвестная переменная: " + name);
      }
    } else if (expression instanceof BinaryExpression binary) {
      if (!ALLOWED_BINARY_OPERATIONS.contains(binary.getOperation().getType())) {
        throw new DslViolation("Оператор не разрешён: " + binary.getOperation().getText());
      }
    } else if (expression instanceof CastExpression cast) {
      if (!ALLOWED_CASTS.contains(cast.getType().getName())) {
        throw new DslViolation("Приведение типа не разрешено: " + cast.getType().getName());
      }
    }
  }

  /**
   * v1 source runs once while compiling, so a JDK method on a literal is evaluated right there,
   * outside every runtime limit. Methods whose cost depends on their arguments (regular
   * expressions, repetition, formatting) are therefore allowed only on DSL objects, which
   * evaluate lazily under the runtime guards. {@code String.format} stays available with a
   * literal pattern and modest widths.
   */
  private static final Set<String> COSTLY = Set.of("multiply", "replaceAll", "replaceFirst",
      "matches", "split", "format", "find", "findAll", "repeat", "padLeft", "padRight", "center",
      "times", "power", "leftShift", "tokenize", "eachMatch", "count");
  private static final java.util.regex.Pattern WIDE_FORMAT =
      java.util.regex.Pattern.compile("%[^a-zA-Z%]*(\\d{4,}|\\*)");

  private static void checkCompileTimeCost(MethodCallExpression call, String name) {
    if (!COSTLY.contains(name) || call.isImplicitThis()
        || dslRooted(call.getObjectExpression())) {
      return;
    }
    if ("format".equals(name) && call.getObjectExpression()
        instanceof org.codehaus.groovy.ast.expr.ClassExpression type
        && "java.lang.String".equals(type.getType().getName())
        && call.getArguments() instanceof org.codehaus.groovy.ast.expr.TupleExpression args
        && !args.getExpressions().isEmpty()
        && args.getExpression(0) instanceof org.codehaus.groovy.ast.expr.ConstantExpression c
        && c.getValue() instanceof String pattern && pattern.length() <= 500
        && !WIDE_FORMAT.matcher(pattern).find()) {
      return;
    }
    throw new DslViolation("Метод " + name + " можно вызывать только у объектов скрипта "
        + "(message.text, text(...), number(...)), а не у готовых строк и чисел");
  }

  /** Whether an expression is a DSL object: rooted in a binding variable or a DSL function. */
  private static boolean dslRooted(Expression expression) {
    Expression current = expression;
    while (true) {
      if (current instanceof MethodCallExpression call) {
        if (call.isImplicitThis()) {
          return true; // text(...), number(...), request()...
        }
        String name = call.getMethodAsString();
        if (name == null || !DSL_METHOD_NAMES.contains(name) || PLAIN_VALUE.contains(name)) {
          return false; // e.g. user.toString(): a plain String from here on
        }
        current = call.getObjectExpression();
      } else if (current instanceof StaticMethodCallExpression call) {
        // statically imported DSL functions: text(...), number(...), request()...
        return call.getOwnerType().getName().startsWith("ru.holyway.botplatform.");
      } else if (current instanceof PropertyExpression property) {
        current = property.getObjectExpression();
      } else if (current instanceof VariableExpression variable) {
        String name = variable.getName();
        // calls on the script object are DSL functions: text(...), number(...), request()...
        return BINDING_VARIABLES.contains(name) || "this".equals(name);
      } else {
        return false; // literals, classes, operators, local variables
      }
    }
  }

  /** Applies {@link #check} to an expression tree and every expression nested in it. */
  private static final class DeepChecker extends org.codehaus.groovy.ast.CodeVisitorSupport {
    private final Set<String> declared;

    DeepChecker(Set<String> declared) {
      this.declared = declared;
    }

    @Override
    public void visitMethodCallExpression(MethodCallExpression e) {
      check(e, declared);
      super.visitMethodCallExpression(e);
    }

    @Override
    public void visitStaticMethodCallExpression(StaticMethodCallExpression e) {
      check(e, declared);
      super.visitStaticMethodCallExpression(e);
    }

    @Override
    public void visitPropertyExpression(PropertyExpression e) {
      check(e, declared);
      super.visitPropertyExpression(e);
    }

    @Override
    public void visitAttributeExpression(AttributeExpression e) {
      check(e, declared);
    }

    @Override
    public void visitVariableExpression(VariableExpression e) {
      check(e, declared);
    }

    @Override
    public void visitBinaryExpression(BinaryExpression e) {
      check(e, declared);
      super.visitBinaryExpression(e);
    }

    @Override
    public void visitCastExpression(CastExpression e) {
      check(e, declared);
      super.visitCastExpression(e);
    }

    @Override
    public void visitClosureExpression(ClosureExpression e) {
      check(e, declared);
    }

    @Override
    public void visitMethodPointerExpression(MethodPointerExpression e) {
      check(e, declared);
    }

    @Override
    public void visitConstructorCallExpression(ConstructorCallExpression e) {
      check(e, declared);
    }

    @Override
    public void visitArrayExpression(ArrayExpression e) {
      check(e, declared);
    }

    @Override
    public void visitGStringExpression(org.codehaus.groovy.ast.expr.GStringExpression e) {
      check(e, declared);
    }

    @Override
    public void visitMethodReferenceExpression(
        org.codehaus.groovy.ast.expr.MethodReferenceExpression e) {
      throw new DslViolation("Ссылки на методы (.& и ::) запрещены");
    }

    @Override
    public void visitLambdaExpression(org.codehaus.groovy.ast.expr.LambdaExpression e) {
      throw new DslViolation("Замыкания и лямбды запрещены");
    }
  }
}
