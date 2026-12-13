package ru.holyway.botplatform.storage.mongo;

import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import ru.holyway.botplatform.storage.ChatInfo;
import ru.holyway.botplatform.storage.ChatInfoStore;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Optional;

public class MongoChatInfoStore implements ChatInfoStore {

  static final String COLLECTION = "chats";

  private final MongoTemplate mongo;

  public MongoChatInfoStore(MongoTemplate mongo) {
    this.mongo = mongo;
  }

  @Override
  public void touch(String chatId, String title, String type, Instant now) {
    Update update = new Update().set("lastSeen", Date.from(now))
        .setOnInsert("firstSeen", Date.from(now));
    if (title != null) {
      update.set("title", title);
    }
    if (type != null) {
      update.set("type", type);
    }
    mongo.upsert(Query.query(Criteria.where("_id").is(chatId)), update, COLLECTION);
  }

  @Override
  public Optional<ChatInfo> find(String chatId) {
    return Optional.ofNullable(mongo.findById(chatId, Document.class, COLLECTION))
        .map(MongoChatInfoStore::map);
  }

  @Override
  public List<ChatInfo> all() {
    return mongo.findAll(Document.class, COLLECTION).stream().map(MongoChatInfoStore::map)
        .toList();
  }

  private static ChatInfo map(Document d) {
    return new ChatInfo(d.getString("_id"), d.getString("title"), d.getString("type"),
        MongoSupport.instant(d.get("firstSeen", Date.class)),
        MongoSupport.instant(d.get("lastSeen", Date.class)));
  }
}
