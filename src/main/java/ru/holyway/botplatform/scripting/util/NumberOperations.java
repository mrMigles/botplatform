package ru.holyway.botplatform.scripting.util;

import ru.holyway.botplatform.scripting.ScriptContext;
import ru.holyway.botplatform.scripting.entity.AbstractNumber;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

public class NumberOperations extends AbstractNumber {

  private List<NumberOperation> objectMap = new ArrayList<>();

  private boolean isLong = true;

  private enum Operation {
    ADDITION, SUBTRACT, DIVIDE, MULTIPLY, MOD, POW, ROUND
  }

  public NumberOperations add(Number number) {
    objectMap.add(new NumberOperation(Operation.ADDITION, number));
    return this;
  }

  public NumberOperations add(Function<ScriptContext, ?> functionNumber) {
    objectMap.add(new NumberOperation(Operation.ADDITION, functionNumber));
    return this;
  }

  public NumberOperations divide(Number number) {
    objectMap.add(new NumberOperation(Operation.DIVIDE, number));
    return this;
  }

  public NumberOperations divide(Function<ScriptContext, ?> functionNumber) {
    objectMap.add(new NumberOperation(Operation.DIVIDE, functionNumber));
    return this;
  }

  public NumberOperations subtract(Number number) {
    objectMap.add(new NumberOperation(Operation.SUBTRACT, number));
    return this;
  }

  public NumberOperations subtract(Function<ScriptContext, ?> functionNumber) {
    objectMap.add(new NumberOperation(Operation.SUBTRACT, functionNumber));
    return this;
  }

  public NumberOperations multiply(Number number) {
    objectMap.add(new NumberOperation(Operation.MULTIPLY, number));
    return this;
  }

  public NumberOperations multiply(Function<ScriptContext, ?> functionNumber) {
    objectMap.add(new NumberOperation(Operation.MULTIPLY, functionNumber));
    return this;
  }

  public NumberOperations mod(Number number) {
    objectMap.add(new NumberOperation(Operation.MOD, number));
    return this;
  }

  public NumberOperations mod(Function<ScriptContext, ?> functionNumber) {
    objectMap.add(new NumberOperation(Operation.MOD, functionNumber));
    return this;
  }

  /** Raises the current value to {@code number}, e.g. {@code .pow(2)} or {@code .pow(1/3)}. */
  public NumberOperations pow(Number number) {
    objectMap.add(new NumberOperation(Operation.POW, number));
    return this;
  }

  public NumberOperations pow(Function<ScriptContext, ?> functionNumber) {
    objectMap.add(new NumberOperation(Operation.POW, functionNumber));
    return this;
  }

  /**
   * Rounds to a step of {@code 1/precision}: {@code .round(100)} keeps two decimals,
   * {@code .round(1)} rounds to an integer.
   */
  public NumberOperations round(Number precision) {
    objectMap.add(new NumberOperation(Operation.ROUND, precision));
    return this;
  }

  public NumberOperations round() {
    return round(1);
  }

  private NumberOperations onlyLong(boolean onlyLong) {
    this.isLong = onlyLong;
    return this;
  }


  @Override
  public Function<ScriptContext, Number> value() {
    return scriptContext -> {

      Double result = 0D;
      for (NumberOperation opEntry : objectMap) {
        Double opValue = opEntry.value(scriptContext);
        switch (opEntry.getOperation()) {
          case ADDITION:
            result += opValue;
            break;
          case DIVIDE:
            result /= opValue;
            break;
          case SUBTRACT:
            result -= opValue;
            break;
          case MULTIPLY:
            result *= opValue;
            break;
          case MOD:
            result %= opValue;
            break;
          case POW:
            result = Math.pow(result, opValue);
            break;
          case ROUND:
            double step = opValue == null || opValue == 0 ? 1 : opValue;
            result = Math.round(result * step) / step;
            break;
        }
      }
      // number(...) used to print whole values as "1000.0": the old ternary promoted the long
      // back to double. Whole results are integers now; fractions are never truncated.
      if (isLong && !result.isInfinite() && !result.isNaN() && result == Math.rint(result)
          && Math.abs(result) < 9.0e15) {
        return result.longValue();
      }
      return result;
    };
  }

  private Function<ScriptContext, Double> convert(Function<ScriptContext, Object> functionNumber) {
    return scriptContext -> Double.parseDouble(functionNumber.apply(scriptContext).toString());
  }

  public static NumberOperations number(Number number) {
    return new NumberOperations().add(number);
  }

  public static NumberOperations number(Function<ScriptContext, Object> stringFunction) {
    return new NumberOperations().add(stringFunction);
  }

  /** Fractional number: like {@code number(...)} but keeps decimals ({@code numberd("2.5")}). */
  public static NumberOperations numberd(Number number) {
    return new NumberOperations().onlyLong(false).add(number);
  }

  public static NumberOperations numberd(Function<ScriptContext, Object> stringFunction) {
    return new NumberOperations().onlyLong(false).add(stringFunction);
  }


  public NumberOperations asDouble() {
    return number(scriptContext -> String.valueOf(value().apply(scriptContext).doubleValue()))
        .onlyLong(false);
  }

  public NumberOperations asLong() {
    return number(scriptContext -> String.valueOf(value().apply(scriptContext).longValue()));
  }

  public Function<ScriptContext, Long> longValue() {
    return scriptContext -> asLong().apply(scriptContext).longValue();
  }

  private static final java.util.regex.Pattern NUMBER_IN_TEXT =
      java.util.regex.Pattern.compile("-?\\d+(?:[.,]\\d+)?");

  /** Parses "42", "4.2", or a number inside text such as "12 990 ₸" or "цена: 4,5". */
  static Double parse(String text) {
    String trimmed = text.trim();
    if (trimmed.isEmpty()) {
      return 0D;
    }
    try {
      return Double.parseDouble(trimmed);
    } catch (NumberFormatException e) {
      String compact = trimmed.replaceAll("(?<=\\d)[\\s\\u00a0\\u202f](?=\\d)", "");
      java.util.regex.Matcher m = NUMBER_IN_TEXT.matcher(compact);
      if (m.find()) {
        return Double.parseDouble(m.group().replace(',', '.'));
      }
      throw e;
    }
  }

  private static class NumberOperation {
    private Operation operation;
    private Number value;
    private Function<ScriptContext, ?> functionValue;

    public NumberOperation(Operation operation, Number value) {
      this.operation = operation;
      this.value = value;
    }

    public NumberOperation(Operation operation, Function<ScriptContext, ?> functionValue) {
      this.operation = operation;
      this.functionValue = functionValue;
    }

    public Operation getOperation() {
      return operation;
    }

    public Double value(ScriptContext scriptContext) {
      if (value != null) {
        return Double.parseDouble(value.toString());
      } else if (functionValue != null) {
        Object raw = functionValue.apply(scriptContext);
        return parse(raw == null ? "" : raw.toString());
      }
      return null;
    }
  }
}
