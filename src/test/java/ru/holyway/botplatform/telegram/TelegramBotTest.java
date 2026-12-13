package ru.holyway.botplatform.telegram;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class TelegramBotTest {

  @Test
  void partitionAlwaysInRangeAndStable() {
    long[] ids = {0, 1, -1, 42, -100123456789L, Long.MAX_VALUE, Long.MIN_VALUE,
        Integer.MIN_VALUE};
    for (int parts : new int[]{1, 2, 7, 16}) {
      for (long id : ids) {
        int p = TelegramBot.partition(id, parts);
        assertTrue(p >= 0 && p < parts, id + " / " + parts + " -> " + p);
        assertEquals(p, TelegramBot.partition(id, parts));
      }
    }
  }

  @Test
  void partitionSpreadsChats() {
    Set<Integer> used = new HashSet<>();
    for (long id = -100000; id < -99900; id++) {
      used.add(TelegramBot.partition(id, 8));
    }
    assertEquals(8, used.size());
  }
}
