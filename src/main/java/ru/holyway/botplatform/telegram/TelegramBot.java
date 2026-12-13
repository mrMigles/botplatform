package ru.holyway.botplatform.telegram;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.bots.DefaultBotOptions;
import org.telegram.telegrambots.bots.TelegramLongPollingBot;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import ru.holyway.botplatform.config.BotProperties;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Long polling bot. Updates are partitioned by chat id over a fixed set of worker threads:
 * updates of one chat are processed strictly in order, different chats in parallel.
 */
public class TelegramBot extends TelegramLongPollingBot {

  private static final Logger LOGGER = LoggerFactory.getLogger(TelegramBot.class);

  private final String username;
  private final List<BlockingQueue<Update>> queues = new ArrayList<>();
  private final List<Thread> workers = new ArrayList<>();
  private final ExecutorService inlineExecutor = Executors.newFixedThreadPool(2, r -> {
    Thread t = new Thread(r, "tg-inline");
    t.setDaemon(true);
    return t;
  });
  private volatile UpdateHandler handler;
  private volatile Consumer<Update> inlineHandler = u -> { };
  private volatile boolean running = true;

  public TelegramBot(BotProperties properties) {
    super(new DefaultBotOptions(), properties.telegram().token());
    this.username = properties.telegram().username();
    int threads = Math.max(1, properties.workers().threads());
    for (int i = 0; i < threads; i++) {
      BlockingQueue<Update> queue = new LinkedBlockingQueue<>(properties.workers().queueSize());
      queues.add(queue);
      Thread worker = new Thread(() -> work(queue), "tg-worker-" + i);
      worker.setDaemon(true);
      workers.add(worker);
      worker.start();
    }
  }

  public void setHandler(UpdateHandler handler) {
    this.handler = handler;
  }

  public void setInlineHandler(Consumer<Update> inlineHandler) {
    this.inlineHandler = inlineHandler;
  }

  @Override
  public void onUpdateReceived(Update update) {
    if (update.hasInlineQuery()) {
      inlineExecutor.execute(() -> {
        try {
          inlineHandler.accept(update);
        } catch (Exception e) {
          LOGGER.warn("Inline query failed: {}", e.getMessage());
        }
      });
      return;
    }
    Long chatId = chatId(update);
    if (chatId == null) {
      return;
    }
    BlockingQueue<Update> queue = queues.get(partition(chatId, queues.size()));
    if (queue.remainingCapacity() < 10) {
      LOGGER.warn("Worker queue for chat {} is almost full", chatId);
    }
    try {
      queue.put(update); // back pressure on the polling thread instead of dropping updates
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  static Long chatId(Update update) {
    Message message = update.hasChannelPost() ? update.getChannelPost() : update.getMessage();
    if (message != null) {
      return message.getChatId();
    }
    if (update.hasCallbackQuery() && update.getCallbackQuery().getMessage() != null) {
      return update.getCallbackQuery().getMessage().getChatId();
    }
    return null;
  }

  static int partition(long chatId, int partitions) {
    return Math.floorMod(Long.hashCode(chatId), partitions);
  }

  private void work(BlockingQueue<Update> queue) {
    while (running) {
      try {
        Update update = queue.take();
        UpdateHandler current = handler;
        if (current != null) {
          current.handle(update, this);
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      } catch (Throwable e) {
        LOGGER.error("Error while processing update", e);
      }
    }
  }

  /** Updates waiting in each partition, for monitoring. */
  public int[] queueDepths() {
    return queues.stream().mapToInt(BlockingQueue::size).toArray();
  }

  public int workerCount() {
    return workers.size();
  }

  public void shutdown() {
    running = false;
    workers.forEach(Thread::interrupt);
    inlineExecutor.shutdownNow();
    try {
      inlineExecutor.awaitTermination(2, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @Override
  public String getBotUsername() {
    return username;
  }
}
