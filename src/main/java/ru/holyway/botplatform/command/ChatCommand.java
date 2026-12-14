package ru.holyway.botplatform.command;

import java.util.List;

public interface ChatCommand {

  /** Command names without the slash, the first one is shown in the menu. */
  List<String> names();

  /** One line description for /help and the Telegram command menu; null hides the command. */
  String description();

  /**
   * Whether chat scripts should still see the message. Informational commands (like /help)
   * historically did not stop scripts, management commands did.
   */
  default boolean consumes() {
    return true;
  }

  void handle(CommandContext ctx) throws Exception;
}
