package ru.holyway.botplatform.command;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CommandRouterTest {

  @Test
  void simpleCommand() {
    CommandRouter.Parsed p = CommandRouter.parse("/list", "MyBot");
    assertEquals("list", p.name());
    assertEquals("", p.args());
    assertTrue(p.forUs());
  }

  @Test
  void commandWithTargetAndArgs() {
    CommandRouter.Parsed p = CommandRouter.parse("/list@MyBot foo bar", "MyBot");
    assertEquals("list", p.name());
    assertEquals("foo bar", p.args());
    assertTrue(p.forUs());
  }

  @Test
  void otherBotIsNotForUs() {
    CommandRouter.Parsed p = CommandRouter.parse("/list@OtherBot", "MyBot");
    assertEquals("list", p.name());
    assertFalse(p.forUs());
  }

  @Test
  void targetCaseInsensitive() {
    assertTrue(CommandRouter.parse("/list@mybot", "MyBot").forUs());
    assertTrue(CommandRouter.parse("/list@MYBOT x", "mybot").forUs());
  }

  @Test
  void nameLowerCased() {
    assertEquals("list", CommandRouter.parse("/LiSt", "b").name());
  }

  @Test
  void notACommand() {
    assertNull(CommandRouter.parse("/", "b"));
    assertNull(CommandRouter.parse("hello", "b"));
    assertNull(CommandRouter.parse("", "b"));
    assertNull(CommandRouter.parse(null, "b"));
    assertNull(CommandRouter.parse(" /list", "b"));
  }

  @Test
  void emptyBotUsernameAcceptsAnyTarget() {
    assertTrue(CommandRouter.parse("/list@Anyone", "").forUs());
  }

  @Test
  void multilineArgsPreserved() {
    CommandRouter.Parsed p = CommandRouter.parse("/add\nline1\nline2", "b");
    assertEquals("add", p.name());
    assertEquals("line1\nline2", p.args());
  }

  @Test
  void trailingSpaceGivesEmptyArgs() {
    assertEquals("", CommandRouter.parse("/list ", "b").args());
  }
}
