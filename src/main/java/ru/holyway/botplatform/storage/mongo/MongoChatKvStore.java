package ru.holyway.botplatform.storage.mongo;

import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import ru.holyway.botplatform.storage.ChatKvStore;
import ru.holyway.botplatform.storage.Values;

import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;

public class MongoChatKvStore implements ChatKvStore {

  static final String COLLECTION = "chat_kv";

  private final MongoTemplate mongo;

  public MongoChatKvStore(MongoTemplate mongo) {
    this.mongo = mongo;
    MongoSupport.ensureIndex(mongo, COLLECTION,
        new Index().on("chatId", Sort.Direction.ASC).on("key", Sort.Direction.ASC));
  }

  @Override
  public Object get(String chatId, String key) {
    Document d = mongo.findById(MongoSupport.id(chatId, key), Document.class, COLLECTION);
    return d == null ? null : d.get("value");
  }

  @Override
  public void put(String chatId, String key, Object value) {
    if (value == null) {
      remove(chatId, key);
      return;
    }
    mongo.upsert(byId(chatId, key), new Update()
        .set("chatId", chatId).set("key", key).set("value", value).set("updatedAt", new Date()),
        COLLECTION);
  }

  @Override
  public long increment(String chatId, String key, long delta) {
    try {
      Document d = mongo.findAndModify(byId(chatId, key), new Update()
              .inc("value", delta).set("chatId", chatId).set("key", key)
              .set("updatedAt", new Date()),
          FindAndModifyOptions.options().upsert(true).returnNew(true), Document.class, COLLECTION);
      return d == null ? delta : ((Number) d.get("value")).longValue();
    } catch (Exception nonNumeric) {
      // legacy values may be strings like "5": convert with optimistic concurrency
      for (int attempt = 0; attempt < 10; attempt++) {
        Object current = get(chatId, key);
        long next = Values.toLong(current) + delta;
        Query query = byId(chatId, key).addCriteria(Criteria.where("value").is(current));
        if (mongo.updateFirst(query, new Update().set("value", next).set("updatedAt", new Date()),
            COLLECTION).getModifiedCount() > 0) {
          return next;
        }
      }
      throw new IllegalStateException("Could not increment " + key, nonNumeric);
    }
  }

  @Override
  public boolean remove(String chatId, String key) {
    return mongo.remove(byId(chatId, key), COLLECTION).getDeletedCount() > 0;
  }

  @Override
  public Map<String, Object> list(String chatId, int limit) {
    Map<String, Object> result = new LinkedHashMap<>();
    mongo.find(Query.query(Criteria.where("chatId").is(chatId)).with(Sort.by("key")).limit(limit),
        Document.class, COLLECTION).forEach(d -> result.put(d.getString("key"), d.get("value")));
    return result;
  }

  private static Query byId(String chatId, String key) {
    return Query.query(Criteria.where("_id").is(MongoSupport.id(chatId, key)));
  }

}
