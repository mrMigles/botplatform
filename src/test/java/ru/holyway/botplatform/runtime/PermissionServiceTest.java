package ru.holyway.botplatform.runtime;

import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberMember;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberRestricted;
import org.telegram.telegrambots.meta.bots.AbsSender;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PermissionServiceTest {

  @Test
  void restrictedUserWhoLeftIsNotAMemberAndLeavingResetsTheCache() throws Exception {
    AbsSender sender = mock(AbsSender.class);
    PermissionService permissions = new PermissionService(() -> sender,
        RuntimeTestSupport.properties(100, 20000));
    User user = new User(7L, "U", false);
    ChatMemberRestricted left = new ChatMemberRestricted();
    left.setUser(user);
    left.setIsMember(false);
    when(sender.execute(any(GetChatMember.class))).thenReturn(left);
    assertEquals("left", permissions.memberStatus("-100", 7));

    ChatMemberMember member = new ChatMemberMember();
    member.setUser(user);
    when(sender.execute(any(GetChatMember.class))).thenReturn(member);
    assertEquals("left", permissions.memberStatus("-100", 7), "cached for a few seconds");
    permissions.invalidateMember("-100", 7);
    assertEquals("member", permissions.memberStatus("-100", 7));
  }

  @Test
  void botAdminsHaveNoRightsInsideChats() throws Exception {
    AbsSender sender = mock(AbsSender.class);
    ru.holyway.botplatform.config.BotProperties properties =
        mock(ru.holyway.botplatform.config.BotProperties.class);
    when(properties.adminIds()).thenReturn(java.util.Set.of(7L));
    PermissionService permissions = new PermissionService(() -> sender, properties);
    ChatMemberMember member = new ChatMemberMember();
    member.setUser(new User(7L, "U", false));
    when(sender.execute(any(GetChatMember.class))).thenReturn(member);
    assertTrue(permissions.isBotAdmin(7));
    assertFalse(permissions.isChatAdmin("-100", 7), "a plain member of the group");
    assertTrue(permissions.isChatAdmin("7", 7), "own private chat");
  }
}
