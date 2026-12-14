package ru.holyway.botplatform.stats;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/**
 * PNG charts for the admin statistics (Java2D, headless). Dark theme, validated reference
 * palette: one blue series per panel, errors in the reserved critical red with a legend, thin
 * bars with rounded data ends anchored to the baseline, recessive grid, no dual axes - two
 * measures get two stacked panels instead.
 */
public final class ChartRenderer {

  static final Color SURFACE = new Color(0x1a1a19);
  static final Color TEXT_PRIMARY = new Color(0xf0efec);
  static final Color TEXT_SECONDARY = new Color(0xc3c2b7);
  static final Color MUTED = new Color(0x898781);
  static final Color GRID = new Color(0x2c2c2a);
  static final Color SERIES = new Color(0x3987e5);
  static final Color CRITICAL = new Color(0xd03b3b);

  private static final int WIDTH = 1000;
  private static final String FONT = pickFont();

  private ChartRenderer() {
  }

  /** One bar series (optionally with an error part stacked on top). */
  public record Panel(String title, List<Long> values, List<Long> errors) {
  }

  private static String pickFont() {
    Set<String> available = Set.of(GraphicsEnvironment.getLocalGraphicsEnvironment()
        .getAvailableFontFamilyNames());
    for (String candidate : List.of("DejaVu Sans", "Segoe UI", "Arial")) {
      if (available.contains(candidate)) {
        return candidate;
      }
    }
    return Font.SANS_SERIF;
  }

  /**
   * Vertical bar panels sharing one x axis (time buckets).
   *
   * @param labels x labels, one per bucket (only some are drawn)
   */
  public static byte[] timeline(String title, String subtitle, List<String> labels,
                                List<Panel> panels) {
    int panelHeight = 230;
    int top = 96;
    int height = top + panels.size() * (panelHeight + 40) + 40;
    BufferedImage image = new BufferedImage(WIDTH, height, BufferedImage.TYPE_INT_RGB);
    java.awt.Graphics2D g = graphics(image);
    header(g, title, subtitle);
    int left = 70;
    int right = WIDTH - 30;
    int y = top;
    for (Panel panel : panels) {
      boolean hasErrors = panel.errors() != null
          && panel.errors().stream().anyMatch(v -> v != null && v > 0);
      g.setFont(new Font(FONT, Font.BOLD, 17));
      g.setColor(TEXT_PRIMARY);
      g.drawString(panel.title(), left, y + 4);
      if (hasErrors) {
        legend(g, right, y - 10);
      }
      int plotTop = y + 22;
      int plotBottom = y + panelHeight;
      long max = Math.max(1, panel.values().stream().mapToLong(Long::longValue).max().orElse(1));
      long niceMax = niceCeiling(max);
      grid(g, left, right, plotTop, plotBottom, niceMax);
      int n = panel.values().size();
      double slot = (right - left) / (double) Math.max(1, n);
      double barWidth = Math.max(2, slot - 2); // 2px surface gap between adjacent bars
      for (int i = 0; i < n; i++) {
        long total = panel.values().get(i);
        long errors = hasErrors ? Math.min(total, panel.errors().get(i)) : 0;
        double x = left + i * slot + (slot - barWidth) / 2;
        double totalHeight = (plotBottom - plotTop) * (total / (double) niceMax);
        double errorHeight = (plotBottom - plotTop) * (errors / (double) niceMax);
        if (total > 0) {
          bar(g, x, plotBottom - totalHeight, barWidth, totalHeight - errorHeight,
              SERIES, errors == 0);
        }
        if (errors > 0) {
          double errorTop = plotBottom - totalHeight;
          bar(g, x, errorTop, barWidth, Math.max(2, errorHeight - (totalHeight > errorHeight ? 2 : 0)),
              CRITICAL, true);
        }
      }
      // x labels: about 8 evenly spaced
      g.setFont(new Font(FONT, Font.PLAIN, 13));
      g.setColor(MUTED);
      int step = Math.max(1, n / 8);
      for (int i = 0; i < n; i += step) {
        String label = labels.get(i);
        int lx = (int) (left + i * slot + slot / 2 - g.getFontMetrics().stringWidth(label) / 2.0);
        g.drawString(label, Math.max(left, lx), plotBottom + 18);
      }
      y += panelHeight + 40;
    }
    g.dispose();
    return png(image);
  }

  /** Horizontal ranking ("top N") with direct value labels at the bar ends. */
  public static byte[] ranking(String title, String subtitle, List<String> names,
                               List<Long> values, List<Long> errors) {
    int rows = Math.max(1, names.size());
    int rowHeight = 38;
    int top = 100;
    int height = top + rows * rowHeight + 40;
    BufferedImage image = new BufferedImage(WIDTH, height, BufferedImage.TYPE_INT_RGB);
    java.awt.Graphics2D g = graphics(image);
    header(g, title, subtitle);
    boolean hasErrors = errors != null && errors.stream().anyMatch(v -> v > 0);
    if (hasErrors) {
      legend(g, WIDTH - 30, top - 30);
    }
    int labelWidth = 300;
    int left = 30 + labelWidth;
    int right = WIDTH - 110;
    long max = Math.max(1, values.stream().mapToLong(Long::longValue).max().orElse(1));
    Font nameFont = new Font(FONT, Font.PLAIN, 15);
    Font valueFont = new Font(FONT, Font.BOLD, 15);
    for (int i = 0; i < names.size(); i++) {
      int y = top + i * rowHeight;
      g.setFont(nameFont);
      g.setColor(TEXT_SECONDARY);
      g.drawString(fit(g, names.get(i), labelWidth - 16), 30, y + 21);
      double width = (right - left) * (values.get(i) / (double) max);
      long errorCount = hasErrors ? Math.min(values.get(i), errors.get(i)) : 0;
      double errorWidth = (right - left) * (errorCount / (double) max);
      if (width > 0) {
        horizontalBar(g, left, y + 6, Math.max(2, width - errorWidth), 22, SERIES,
            errorCount == 0);
      }
      if (errorCount > 0) {
        horizontalBar(g, left + width - errorWidth + (width > errorWidth ? 2 : 0), y + 6,
            Math.max(2, errorWidth - (width > errorWidth ? 2 : 0)), 22, CRITICAL, true);
      }
      g.setFont(valueFont);
      g.setColor(TEXT_PRIMARY);
      String value = format(values.get(i)) + (errorCount > 0 ? "  (" + format(errorCount) + " ош.)" : "");
      g.drawString(value, (int) (left + width + 8), y + 23);
    }
    if (names.isEmpty()) {
      g.setFont(new Font(FONT, Font.PLAIN, 16));
      g.setColor(MUTED);
      g.drawString("Нет данных за период", 30, top + 24);
    }
    g.dispose();
    return png(image);
  }

  private static java.awt.Graphics2D graphics(BufferedImage image) {
    java.awt.Graphics2D g = image.createGraphics();
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
        RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB);
    g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
    g.setColor(SURFACE);
    g.fillRect(0, 0, image.getWidth(), image.getHeight());
    return g;
  }

  private static void header(java.awt.Graphics2D g, String title, String subtitle) {
    g.setFont(new Font(FONT, Font.BOLD, 24));
    g.setColor(TEXT_PRIMARY);
    g.drawString(title, 30, 42);
    g.setFont(new Font(FONT, Font.PLAIN, 15));
    g.setColor(TEXT_SECONDARY);
    g.drawString(subtitle, 30, 66);
  }

  private static void legend(java.awt.Graphics2D g, int right, int y) {
    g.setFont(new Font(FONT, Font.PLAIN, 14));
    FontMetrics fm = g.getFontMetrics();
    String ok = "успешно";
    String failed = "ошибки";
    int x = right - fm.stringWidth(failed) - 20 - fm.stringWidth(ok) - 40;
    g.setColor(SERIES);
    g.fill(new RoundRectangle2D.Double(x, y - 11, 12, 12, 4, 4));
    g.setColor(TEXT_SECONDARY);
    g.drawString(ok, x + 18, y);
    x += 18 + fm.stringWidth(ok) + 22;
    g.setColor(CRITICAL);
    g.fill(new RoundRectangle2D.Double(x, y - 11, 12, 12, 4, 4));
    g.setColor(TEXT_SECONDARY);
    g.drawString(failed, x + 18, y);
  }

  private static void grid(java.awt.Graphics2D g, int left, int right, int top, int bottom,
                           long max) {
    g.setFont(new Font(FONT, Font.PLAIN, 12));
    g.setStroke(new BasicStroke(1f));
    for (int i = 0; i <= 4; i++) {
      int y = bottom - (bottom - top) * i / 4;
      g.setColor(GRID);
      g.drawLine(left, y, right, y);
      String label = format(max * i / 4);
      g.setColor(MUTED);
      g.drawString(label, left - 8 - g.getFontMetrics().stringWidth(label), y + 4);
    }
  }

  /** Vertical bar, rounded (4px) only at the data end, square on the baseline. */
  private static void bar(java.awt.Graphics2D g, double x, double y, double w, double h,
                          Color color, boolean roundedTop) {
    if (h <= 0) {
      return;
    }
    g.setColor(color);
    if (roundedTop && h > 4) {
      g.fill(new RoundRectangle2D.Double(x, y, w, h, 8, 8));
      g.fill(new java.awt.geom.Rectangle2D.Double(x, y + 4, w, h - 4));
    } else {
      g.fill(new java.awt.geom.Rectangle2D.Double(x, y, w, h));
    }
  }

  private static void horizontalBar(java.awt.Graphics2D g, double x, double y, double w,
                                    double h, Color color, boolean roundedEnd) {
    g.setColor(color);
    if (roundedEnd && w > 4) {
      g.fill(new RoundRectangle2D.Double(x, y, w, h, 8, 8));
      g.fill(new java.awt.geom.Rectangle2D.Double(x, y, w - 4, h));
    } else {
      g.fill(new java.awt.geom.Rectangle2D.Double(x, y, w, h));
    }
  }

  private static String fit(java.awt.Graphics2D g, String text, int width) {
    FontMetrics fm = g.getFontMetrics();
    if (fm.stringWidth(text) <= width) {
      return text;
    }
    String cut = text;
    while (cut.length() > 1 && fm.stringWidth(cut + "…") > width) {
      cut = cut.substring(0, cut.length() - 1);
    }
    return cut + "…";
  }

  static long niceCeiling(long value) {
    long[] steps = {1, 2, 4, 5, 8, 10};
    long m = 1;
    while (m * 10 <= value) {
      m *= 10;
    }
    long magnitude = m;
    return Arrays.stream(steps).map(s -> s * magnitude).filter(v -> v >= value).findFirst()
        .orElse(magnitude * 10);
  }

  static String format(long value) {
    if (value >= 1_000_000) {
      return String.format(java.util.Locale.ROOT, "%.1fM", value / 1_000_000.0);
    }
    if (value >= 10_000) {
      return String.format(java.util.Locale.ROOT, "%.1fK", value / 1000.0);
    }
    return String.valueOf(value);
  }

  private static byte[] png(BufferedImage image) {
    try {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ImageIO.write(image, "png", out);
      return out.toByteArray();
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
