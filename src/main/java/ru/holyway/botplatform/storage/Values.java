package ru.holyway.botplatform.storage;

public final class Values {

  private Values() {
  }

  /** Lenient number conversion used for counters: numbers, numeric strings, otherwise 0. */
  public static long toLong(Object value) {
    if (value instanceof Number n) {
      return n.longValue();
    }
    try {
      return value == null ? 0 : (long) Double.parseDouble(value.toString().trim());
    } catch (NumberFormatException e) {
      return 0;
    }
  }
}
