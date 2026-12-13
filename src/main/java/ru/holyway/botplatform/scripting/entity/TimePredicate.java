package ru.holyway.botplatform.scripting.entity;

import org.apache.commons.lang3.StringUtils;
import org.springframework.scheduling.support.CronTrigger;
import ru.holyway.botplatform.scripting.ScriptContext;

import java.time.ZoneId;
import java.util.Arrays;
import java.util.function.Predicate;

public class TimePredicate implements Predicate<ScriptContext> {

  private CronTrigger trigger;

  public TimePredicate(CronTrigger trigger) {
    this.trigger = trigger;
  }

  public static TimePredicate cron(String cron) {
    String[] numbers = StringUtils.split(cron, " ");
    if (numbers.length == 5) {
      cron = "0 " + cron;
    } else if (numbers.length == 6) {
      cron = "0 " + String.join(" ", Arrays.copyOfRange(numbers, 1, 6));
    }
    return new TimePredicate(new CronTrigger(cron));
  }

  /** New: cron in a time zone, e.g. {@code cron("0 9 * * *", "Europe/Moscow")}. */
  public static TimePredicate cron(String cron, String zone) {
    return new TimePredicate(new CronTrigger(cron(cron).getTrigger().getExpression(),
        ZoneId.of(zone)));
  }

  public static TimePredicate every(String everyType) {
    String letter = everyType.substring(everyType.length() - 1);
    Integer number = Integer.valueOf(everyType.substring(0, everyType.length() - 1));
    String cron;
    switch (letter) {
      case "m":
        cron = String.format("0 */%d * * * *", number);
        break;
      case "h":
        cron = String.format("0 0 */%d * * *", number);
        break;
      case "s":
        // sub-minute schedules would hammer Telegram, round up to one minute
        cron = "0 * * * * *";
        break;
      case "d":
        // was "* * * */N * *" which fired every second for a whole day
        cron = String.format("0 0 0 */%d * *", number);
        break;
      default:
        cron = String.format("0 */%d * * * *", number);
    }
    return new TimePredicate(new CronTrigger(cron));
  }

  public CronTrigger getTrigger() {
    return trigger;
  }

  @Override
  public boolean test(ScriptContext scriptContext) {
    return false;
  }


}
