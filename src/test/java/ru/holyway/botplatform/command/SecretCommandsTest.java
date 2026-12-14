package ru.holyway.botplatform.command;

import org.junit.jupiter.api.Test;

import java.util.regex.Matcher;

import static org.junit.jupiter.api.Assertions.*;

class SecretCommandsTest {

  @Test
  void putMatchesBasic() {
    Matcher m = SecretCommands.PUT.matcher("/put \"k\" \"v\"");
    assertTrue(m.matches());
    assertEquals("k", m.group(1));
    assertEquals("v", m.group(2));
  }

  @Test
  void putMatchesBotTargetAndMultiline() {
    Matcher m = SecretCommands.PUT.matcher("/put@bot \"k\" \"multi\nline\"");
    assertTrue(m.matches());
    assertEquals("multi\nline", m.group(2));
  }

  @Test
  void putEmptyValue() {
    Matcher m = SecretCommands.PUT.matcher("/put \"k\" \"\"");
    assertTrue(m.matches());
    assertEquals("", m.group(2));
  }

  @Test
  void putAllowsTrailingWhitespace() {
    assertTrue(SecretCommands.PUT.matcher("/put \"k\" \"v\"  \n").matches());
  }

  @Test
  void putRejectsMissingQuotes() {
    assertFalse(SecretCommands.PUT.matcher("/put k v").matches());
    assertFalse(SecretCommands.PUT.matcher("/put \"k\" v").matches());
    assertFalse(SecretCommands.PUT.matcher("/put k \"v\"").matches());
    assertFalse(SecretCommands.PUT.matcher("/put \"k\"").matches());
    assertFalse(SecretCommands.PUT.matcher("/putx \"k\" \"v\"").matches());
  }

  @Test
  void maskShortValuesFully() {
    assertEquals("", SecretCommands.mask(null));
    assertEquals("****", SecretCommands.mask(""));
    assertEquals("****", SecretCommands.mask("a"));
    assertEquals("****", SecretCommands.mask("abcd"));
  }

  @Test
  void maskLongValuesKeepEnds() {
    assertEquals("ab****de", SecretCommands.mask("abcde"));
    assertEquals("12****90", SecretCommands.mask("1234567890"));
  }
}
