package ru.holyway.botplatform.ai;

import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.stickers.Sticker;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** "/ai ..." sent as a reply hands the replied message's ids to the model. */
class ReplyContextTest {

  @Test
  void stickerAndAuthorAreDescribed() {
    Message m = new Message();
    m.setMessageId(77);
    User u = new User(12345L, "Петя", false);
    u.setUserName("petya");
    m.setFrom(u);
    Sticker s = new Sticker();
    s.setFileId("CAACAgIAAxk-file");
    s.setEmoji("😂");
    s.setSetName("HotCherry");
    m.setSticker(s);
    String context = AiAgentService.replyContext(m);
    assertTrue(context.contains("id=12345"), context);
    assertTrue(context.contains("@petya"), context);
    assertTrue(context.contains("fileId=CAACAgIAAxk-file"), context);
    assertTrue(context.contains("set=HotCherry"), context);
    assertTrue(context.contains("emoji=😂"), context);
  }

  @Test
  void textIsTruncated() {
    Message m = new Message();
    m.setText("а".repeat(5000));
    String context = AiAgentService.replyContext(m);
    assertTrue(context.getBytes(StandardCharsets.UTF_8).length < 4000);
    assertFalse(context.contains("sticker"));
  }

  @Test
  void promptForbidsCensoring() throws Exception {
    try (var in = AiAgentService.class.getResourceAsStream("/ai/system-prompt.md")) {
      String prompt = new String(in.readAllBytes(), StandardCharsets.UTF_8);
      assertTrue(prompt.contains("Never soften, replace or censor requested wording"));
      assertFalse(prompt.contains("\\\\bкот"), "\\b does not work with Cyrillic");
    }
  }
}
