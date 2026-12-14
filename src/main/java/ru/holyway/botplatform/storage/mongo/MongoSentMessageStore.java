package ru.holyway.botplatform.storage.mongo;

import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import ru.holyway.botplatform.storage.SentMessageStore;

import java.time.Duration;
import java.util.Date;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Bot message → script, kept 30 days. Writes go through a small background queue so sending a
 * message never waits for the database; under overload records are dropped, not scripts.
 */
public class MongoSentMessageStore implements SentMessageStore {

  private static final Logger LOGGER = LoggerFactory.getLogger(MongoSentMessageStore.class);
  static final String COLLECTION = "sent_messages";

  private final MongoTemplate mongo;
  private final ExecutorService writer = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
      new ArrayBlockingQueue<>(20_000), r -> {
        Thread t = new Thread(r, "sent-messages-writer");
        t.setDaemon(true);
        return t;
      }, new ThreadPoolExecutor.DiscardPolicy());

  public MongoSentMessageStore(MongoTemplate mongo) {
    this.mongo = mongo;
    MongoSupport.ensureIndex(mongo, COLLECTION,
        new Index().on("at", Sort.Direction.ASC).expire(Duration.ofDays(30)));
  }

  @Override
  public void record(String chatId, long messageId, String scriptId) {
    writer.execute(() -> {
      try {
        mongo.save(new Document("_id", chatId + ":" + messageId).append("scriptId", scriptId)
            .append("at", new Date()), COLLECTION);
      } catch (Exception e) {
        LOGGER.debug("Could not record sent message: {}", e.getMessage());
      }
    });
  }

  @Override
  public Optional<String> scriptFor(String chatId, long messageId) {
    Document d = mongo.findById(chatId + ":" + messageId, Document.class, COLLECTION);
    return d == null ? Optional.empty() : Optional.ofNullable(d.getString("scriptId"));
  }
}
