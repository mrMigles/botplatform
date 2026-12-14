package ru.holyway.botplatform.scripting.util;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Regular expressions of v1 scripts run against chat messages, so a pathological pattern plus a
 * crafted message could hang a worker forever (java.util.regex can not be interrupted). Every
 * match here reads its input through a deadline: past one second it fails with an error.
 */
public final class SafeRegex {

  static final long BUDGET_NANOS = 1_000_000_000L;

  private SafeRegex() {
  }

  public static final class RegexTimeoutException extends RuntimeException {
    RegexTimeoutException() {
      super("Регулярное выражение работает слишком долго (больше 1 с) — упростите его");
    }
  }

  private record Deadline(CharSequence text, long deadline) implements CharSequence {
    @Override
    public int length() {
      return text.length();
    }

    @Override
    public char charAt(int index) {
      if (System.nanoTime() > deadline) {
        throw new RegexTimeoutException();
      }
      return text.charAt(index);
    }

    @Override
    public CharSequence subSequence(int start, int end) {
      return new Deadline(text.subSequence(start, end), deadline);
    }

    @Override
    public String toString() {
      return text.toString();
    }
  }

  public static CharSequence guard(String value) {
    return new Deadline(value, System.nanoTime() + BUDGET_NANOS);
  }

  public static Matcher matcher(Pattern pattern, String value) {
    return pattern.matcher(guard(value));
  }

  public static boolean matches(String value, String regex) {
    return Pattern.compile(regex).matcher(guard(value)).matches();
  }

  public static String replaceAll(String value, String regex, String replacement) {
    return Pattern.compile(regex).matcher(guard(value)).replaceAll(replacement);
  }

  public static String[] split(String value, String regex) {
    return Pattern.compile(regex).split(guard(value), 0);
  }
}
