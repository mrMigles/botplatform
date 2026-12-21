package ru.holyway.botplatform.scripting.engine.js;

import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.methods.send.SendChatAction;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;

import java.util.ArrayDeque;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TelegramTypingTest {
  @Test
  void refreshWaitsForSuccessAndStopsEvenWithPendingTimer() throws Exception {
    var sender = mock(AbsSender.class);
    var pending = new CompletableFuture<Boolean>();
    when(sender.executeAsync(any(SendChatAction.class)))
        .thenReturn(pending).thenReturn(CompletableFuture.completedFuture(true));
    var timers = new ArrayDeque<Runnable>();
    Runnable cancel = new TelegramChatGateway(sender).startTyping("-42", timers::add);
    assertTrue(timers.isEmpty());
    pending.complete(true);
    timers.remove().run();
    cancel.run();
    timers.remove().run();
    verify(sender, times(2)).executeAsync(any(SendChatAction.class));
    assertTrue(timers.isEmpty());
  }

  @Test
  void telegramErrorsDoNotBreakRepliesOrScheduleRetries() throws Exception {
    var sender = mock(AbsSender.class);
    when(sender.executeAsync(any(SendChatAction.class)))
        .thenThrow(new TelegramApiException("offline"))
        .thenReturn(CompletableFuture.failedFuture(new TelegramApiException("429")));
    var timers = new ArrayDeque<Runnable>();
    var gateway = new TelegramChatGateway(sender);
    gateway.startTyping("-42", timers::add).run();
    gateway.startTyping("-42", timers::add).run();
    assertTrue(timers.isEmpty());
  }
}
