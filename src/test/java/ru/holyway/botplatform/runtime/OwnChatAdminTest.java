package ru.holyway.botplatform.runtime;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Deleting/editing people's messages, pinning and renaming the chat need an admin's script. */
class OwnChatAdminTest {

  @Test
  void onlyScriptsOfChatAdminsMayModerateTheirChat() {
    PermissionService permissions = mock(PermissionService.class);
    when(permissions.isChatAdmin("-100", 1L)).thenReturn(true);
    DefaultScriptServices services = new DefaultScriptServices(null, null, null, permissions,
        null, null, RuntimeTestSupport.properties(100, 20000));
    assertDoesNotThrow(() -> services.checkOwnChatAdmin("-100", 1, "src"), "admin's script");
    assertDoesNotThrow(() -> services.checkOwnChatAdmin("-100", 0, "src"), "system script");
    assertDoesNotThrow(() -> services.checkOwnChatAdmin("2", 2, "src"), "own private chat");
    SecurityException e = assertThrows(SecurityException.class,
        () -> services.checkOwnChatAdmin("-100", 2, "src"));
    assertTrue(e.getMessage().contains("администратор"), e.getMessage());
    assertFalse(AdminActions.frozen("-100", "src"));
  }
}
