package ru.holyway.botplatform.web;

import org.telegram.telegrambots.meta.bots.AbsSender;
import ru.holyway.botplatform.command.ScriptViews;
import ru.holyway.botplatform.runtime.ScriptRuntime.LoadedScript;

import java.util.function.Supplier;

/** Test access to the package-private change kinds. */
public class WebChangeNotifierAccess {
  private final WebChangeNotifier notifier;

  public WebChangeNotifierAccess(Supplier<AbsSender> sender, ScriptViews views) {
    notifier = new WebChangeNotifier(sender, views);
  }

  public void created(WebUser u, LoadedScript s) {
    notifier.notify(u, s, WebChangeNotifier.Change.CREATED);
  }

  public void edited(WebUser u, LoadedScript s) {
    notifier.notify(u, s, WebChangeNotifier.Change.EDITED);
  }

  public void deleted(WebUser u, LoadedScript s) {
    notifier.notify(u, s, WebChangeNotifier.Change.DELETED);
  }
}
