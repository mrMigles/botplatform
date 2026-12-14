package ru.holyway.botplatform.scripting.util;

import org.junit.jupiter.api.Test;
import ru.holyway.botplatform.scripting.engine.js.ReservedCallbacks;

import static org.junit.jupiter.api.Assertions.*;

class SafeRegexTest {

  @Test
  void catastrophicBacktrackingIsCutOff() {
    String evil = "a".repeat(60) + "!";
    long start = System.nanoTime();
    RuntimeException e = assertThrows(RuntimeException.class,
        () -> SafeRegex.matches(evil, "(.*a){30}"));
    assertTrue(e.getMessage().contains("слишком долго"), e.getMessage());
    assertTrue(System.nanoTime() - start < 5_000_000_000L, "stopped by the deadline");
  }

  @Test
  void ordinaryRegexesWork() {
    assertTrue(SafeRegex.matches("123", "\\d+"));
    assertEquals("a-b-c", SafeRegex.replaceAll("a b c", " ", "-"));
    assertArrayEquals(new String[] {"a", "b"}, SafeRegex.split("a,b", ","));
  }

  @Test
  void botControlCallbacksAreReserved() {
    assertThrows(RuntimeException.class, () -> ReservedCallbacks.check("bp:D:abc"));
    assertThrows(RuntimeException.class, () -> ReservedCallbacks.check("script:1"));
    assertDoesNotThrow(() -> ReservedCallbacks.check("vote:yes"));
    assertDoesNotThrow(() -> ReservedCallbacks.check(null));
  }
}
