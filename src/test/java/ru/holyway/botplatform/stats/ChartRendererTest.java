package ru.holyway.botplatform.stats;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ChartRendererTest {

  @Test
  void rendersTimelineAndRanking() throws Exception {
    List<String> labels = new ArrayList<>();
    List<Long> messages = new ArrayList<>();
    List<Long> runs = new ArrayList<>();
    List<Long> errors = new ArrayList<>();
    for (int i = 0; i < 24; i++) {
      labels.add(String.format("%02d:00", i));
      long base = (long) (40 + 35 * Math.sin(i / 3.0) + (i > 8 && i < 20 ? 60 : 0));
      messages.add(base * 3);
      runs.add(base);
      errors.add(i % 7 == 0 ? base / 4 : 0L);
    }
    byte[] timeline = ChartRenderer.timeline("Активность", "24 ч · сообщения и запуски скриптов",
        labels, List.of(new ChartRenderer.Panel("Сообщения", messages, null),
            new ChartRenderer.Panel("Запуски скриптов", runs, errors)));
    byte[] ranking = ChartRenderer.ranking("Топ чатов", "24 ч · запуски скриптов",
        List.of("Котики и мемы", "Работа: бэкенд", "Семья", "Очень длинное название чата, которое не влезет",
            "-100123456789"), List.of(1520L, 870L, 300L, 120L, 4L), List.of(12L, 0L, 40L, 0L, 0L));
    assertNotNull(ImageIO.read(new ByteArrayInputStream(timeline)));
    assertNotNull(ImageIO.read(new ByteArrayInputStream(ranking)));
    Files.write(Path.of("target/chart-timeline.png"), timeline);
    Files.write(Path.of("target/chart-ranking.png"), ranking);
    byte[] empty = ChartRenderer.ranking("Пусто", "нет данных", List.of(), List.of(), null);
    assertNotNull(ImageIO.read(new ByteArrayInputStream(empty)));
  }

  @Test
  void niceCeilingAndFormat() {
    assertEquals(1, ChartRenderer.niceCeiling(1));
    assertEquals(50, ChartRenderer.niceCeiling(41));
    assertEquals(100, ChartRenderer.niceCeiling(81));
    assertEquals("12.3K", ChartRenderer.format(12_300));
    assertEquals("999", ChartRenderer.format(999));
  }
}
