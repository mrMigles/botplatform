package ru.holyway.botplatform.command;

import ru.holyway.botplatform.runtime.ScriptRuntime.LoadedScript;
import ru.holyway.botplatform.scripting.engine.ScheduleSpec;
import ru.holyway.botplatform.scripting.engine.js.JsCompiledScript;
import ru.holyway.botplatform.scripting.engine.js.JsHost;
import ru.holyway.botplatform.storage.ScriptRecord;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Human readable description of a script for lists: what triggers it and what it does,
 * instead of the first characters of its source.
 */
public final class ScriptDescriber {

  public record Description(String title, List<String> triggers) {

    public String triggersLine() {
      return String.join(", ", triggers);
    }
  }

  private static final Pattern V1_EXACT = Pattern.compile(
      "(text|user)\\s*\\.\\s*(eq|eqic)\\(\\s*\"([^\"]{1,40})\"");
  private static final Pattern V1_CONTAINS = Pattern.compile(
      "\\.\\s*(cic|contains)\\(\\s*\"([^\"]{1,40})\"");
  private static final Pattern V1_STARTS = Pattern.compile("startWith\\(\\s*\"([^\"]{1,40})\"");
  private static final Pattern V1_CRON = Pattern.compile("cron\\(\\s*\"([^\"]+)\"");
  private static final Pattern V1_EVERY = Pattern.compile("every\\(\\s*\"([^\"]+)\"");
  private static final Pattern V1_DICE = Pattern.compile("dice\\.emoji\"\\)\\.eq\\(\\s*\"([^\"]+)\"");

  private ScriptDescriber() {
  }

  public static Description describe(LoadedScript script) {
    ScriptRecord r = script.record();
    List<String> triggers = ScriptRecord.ENGINE_JS.equals(r.engine())
        ? jsTriggers(script) : groovyTriggers(r.source());
    String title = r.name() != null && !r.name().isBlank() ? r.name() : generatedTitle(r, triggers);
    return new Description(title, triggers);
  }

  static String generatedTitle(ScriptRecord r, List<String> triggers) {
    List<String> actions = actions(r.source(), ScriptRecord.ENGINE_JS.equals(r.engine()));
    String trigger = triggers.isEmpty() ? "скрипт" : triggers.get(0);
    return actions.isEmpty() ? trigger : trigger + " → " + String.join(", ", actions);
  }

  static List<String> groovyTriggers(String source) {
    Set<String> result = new LinkedHashSet<>();
    String when = whenPart(source);
    Matcher m = V1_CRON.matcher(when);
    while (m.find()) {
      result.add(cron(m.group(1)));
    }
    m = V1_EVERY.matcher(when);
    while (m.find()) {
      result.add("каждые " + m.group(1));
    }
    m = V1_DICE.matcher(when);
    while (m.find()) {
      result.add("бросок " + m.group(1));
    }
    m = V1_STARTS.matcher(when);
    while (m.find()) {
      String value = m.group(1).strip();
      result.add(value.startsWith("/") ? value : "«" + value + "…»");
    }
    m = V1_EXACT.matcher(when);
    while (m.find()) {
      result.add(m.group(1).equals("user") ? "от @" + m.group(3) : "«" + m.group(3) + "»");
    }
    m = V1_CONTAINS.matcher(when);
    while (m.find()) {
      result.add("…" + m.group(2) + "…");
    }
    if (when.contains("hasSticker") || when.contains("sticker.")) {
      result.add("стикер");
    }
    if (when.contains("hasCallback") || when.contains("callback.data")) {
      result.add("кнопки");
    }
    if (when.contains("matches(") && result.isEmpty()) {
      result.add("регулярка");
    }
    if (when.contains("isReply()") && result.isEmpty()) {
      result.add("ответ на сообщение");
    }
    if (when.contains("any()") && result.isEmpty()) {
      result.add("любое сообщение");
    }
    return limit(result);
  }

  /** The argument of the top level .when(...), where triggers live. */
  static String whenPart(String source) {
    int start = source.indexOf(".when(");
    if (start < 0) {
      return source;
    }
    int depth = 0;
    for (int i = start + 5; i < source.length(); i++) {
      char c = source.charAt(i);
      if (c == '"') {
        i = source.indexOf('"', i + 1);
        if (i < 0) {
          break;
        }
        continue;
      }
      if (c == '(') {
        depth++;
      } else if (c == ')' && --depth == 0) {
        return source.substring(start, i + 1);
      }
    }
    return source.substring(start);
  }

  static List<String> jsTriggers(LoadedScript script) {
    Set<String> result = new LinkedHashSet<>();
    if (script.compiled() instanceof JsCompiledScript compiled) {
      for (JsHost.Registration reg : compiled.registrations()) {
        String detail = reg.detail();
        switch (reg.kind()) {
          case "command" -> {
            for (String name : detail.split(",")) {
              result.add("/" + name);
            }
          }
          case "text" -> result.add(textTrigger(detail));
          case "callback" -> result.add(detail.isEmpty() ? "кнопки" : "кнопки " + detail);
          case "message" -> result.add(detail.isEmpty() ? "любое сообщение" : "сообщения (фильтр)");
          case "sticker" -> result.add(detail.isEmpty() ? "стикер" : "стикер " + detail);
          case "dice" -> result.add(detail.isEmpty() ? "бросок кубика" : "бросок " + detail);
          case "join" -> result.add("вход в чат");
          case "leave" -> result.add("выход из чата");
          case "file" -> result.add(detail.isEmpty() ? "файл" : "файл " + detail);
          default -> result.add(reg.kind());
        }
      }
      for (ScheduleSpec schedule : compiled.schedules()) {
        String spec = schedule.description();
        if (spec.startsWith("every ")) {
          result.add("каждые " + spec.substring(6));
        } else {
          String expression = spec.replaceFirst("^cron ", "");
          String[] parts = expression.split("\\s+");
          // "cron 0 9 * * * Europe/Moscow": the zone is the last token when it contains '/'
          String zone = parts.length > 1 && parts[parts.length - 1].contains("/")
              ? parts[parts.length - 1] : null;
          String cron = zone == null ? expression
              : expression.substring(0, expression.length() - zone.length()).strip();
          result.add(cron(cron) + (zone == null ? "" : " (" + zone.substring(zone.indexOf('/') + 1) + ")"));
        }
      }
    } else {
      Matcher m = Pattern.compile("on\\.command\\(\\s*['\"`]([\\w]+)").matcher(script.record().source());
      while (m.find()) {
        result.add("/" + m.group(1));
      }
    }
    return limit(result);
  }

  static List<String> actions(String source, boolean js) {
    Set<String> result = new LinkedHashSet<>();
    if (source.matches("(?s).*(sendSticker|sendRandomSticker|sendStickerFromSet|replySticker).*")) {
      result.add("стикер");
    }
    if (source.matches("(?s).*(sendPhoto|sendVideo|sendAnimation|sendMedia|replyPhoto).*")) {
      result.add("медиа");
    }
    if (source.matches(js ? "(?s).*\\.(reply|send)\\(.*" : "(?s).*\\.(reply|send)\\(.*")) {
      result.add("отвечает");
    }
    if (source.matches(js ? "(?s).*http\\.\\w+\\(.*" : "(?s).*request\\(\\).*")) {
      result.add("HTTP");
    }
    if (source.contains(".delete(")) {
      result.add("удаляет");
    }
    if (source.contains("forward(")) {
      result.add("пересылает");
    }
    if (source.matches(js ? "(?s).*store\\.\\w+\\(.*" : "(?s).*map\\.\\w+\\(.*")) {
      result.add("хранит данные");
    }
    if (source.contains("buttons:") || source.contains(".button(")) {
      result.add("кнопки");
    }
    return new ArrayList<>(result).subList(0, Math.min(3, result.size()));
  }

  /** "/\\bкот/i" → «…кот…» for simple word patterns, otherwise "текст /re/". */
  static String textTrigger(String detail) {
    if (detail.startsWith("/") && detail.lastIndexOf('/') > 0) {
      String body = detail.substring(1, detail.lastIndexOf('/')).replace("\\b", "")
          .replace("^", "").replace("$", "");
      if (body.matches("[\\p{L}\\d .,!?-]{1,30}")) {
        boolean anchored = detail.contains("^") && detail.contains("$");
        return anchored ? "«" + body + "»" : "…" + body + "…";
      }
      if (body.matches("\\(?[\\p{L}\\d ]+(\\|[\\p{L}\\d ]+)+\\)?")) {
        return "…" + body.replace("(", "").replace(")", "").replace("|", "/") + "…";
      }
      return "текст " + shorten(detail);
    }
    return "«" + shorten(detail) + "»";
  }

  /** Common cron expressions in words: "каждый день в 09:00", "по будням в 10:30". */
  static String cron(String expression) {
    String[] f = expression.trim().split("\\s+");
    if (f.length == 6) {
      f = java.util.Arrays.copyOfRange(f, 1, 6);
    }
    if (f.length == 5 && f[0].matches("\\d{1,2}") && f[1].matches("\\d{1,2}")
        && f[2].equals("*") && f[3].equals("*")) {
      String time = String.format("%02d:%02d", Integer.parseInt(f[1]), Integer.parseInt(f[0]));
      return switch (f[4]) {
        case "*", "?" -> "каждый день в " + time;
        case "1-5", "MON-FRI" -> "по будням в " + time;
        case "6,0", "0,6", "6,7", "SAT,SUN" -> "по выходным в " + time;
        default -> "в " + time + " (дни: " + f[4] + ")";
      };
    }
    if (f.length == 5 && f[0].matches("\\*/\\d+") && f[1].equals("*")) {
      return "каждые " + f[0].substring(2) + " мин";
    }
    if (f.length == 5 && f[0].matches("\\d{1,2}") && f[1].matches("\\*/\\d+")) {
      return "каждые " + f[1].substring(2) + " ч";
    }
    return "по расписанию " + expression;
  }

  private static List<String> limit(Set<String> values) {
    List<String> list = new ArrayList<>(values);
    if (list.size() > 4) {
      List<String> cut = new ArrayList<>(list.subList(0, 4));
      cut.add("+" + (list.size() - 4));
      return cut;
    }
    return list;
  }

  private static String shorten(String text) {
    return text.length() > 30 ? text.substring(0, 29) + "…" : text;
  }
}
