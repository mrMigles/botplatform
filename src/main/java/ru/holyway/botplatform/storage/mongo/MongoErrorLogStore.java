package ru.holyway.botplatform.storage.mongo;

import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import ru.holyway.botplatform.storage.ErrorLogStore;
import ru.holyway.botplatform.storage.ScriptError;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;

public class MongoErrorLogStore implements ErrorLogStore {

  static final String COLLECTION = "script_errors";

  private final MongoTemplate mongo;

  public MongoErrorLogStore(MongoTemplate mongo) {
    this.mongo = mongo;
    MongoSupport.ensureIndex(mongo, COLLECTION,
        new Index().on("at", Sort.Direction.ASC).expire(Duration.ofDays(30)));
    MongoSupport.ensureIndex(mongo, COLLECTION,
        new Index().on("chatId", Sort.Direction.ASC).on("at", Sort.Direction.DESC));
    MongoSupport.ensureIndex(mongo, COLLECTION,
        new Index().on("scriptId", Sort.Direction.ASC).on("at", Sort.Direction.DESC));
  }

  @Override
  public void append(ScriptError e) {
    mongo.insert(new Document("chatId", e.chatId()).append("scriptId", e.scriptId())
        .append("title", e.scriptTitle()).append("message", e.message())
        .append("at", Date.from(e.at())), COLLECTION);
  }

  @Override
  public List<ScriptError> recent(String chatId, int limit) {
    return find(Criteria.where("chatId").is(chatId), limit);
  }

  @Override
  public List<ScriptError> recentForScript(String scriptId, int limit) {
    return find(Criteria.where("scriptId").is(scriptId), limit);
  }

  @Override
  public long countSince(Instant since) {
    return mongo.count(Query.query(Criteria.where("at").gte(Date.from(since))), COLLECTION);
  }

  private List<ScriptError> find(Criteria criteria, int limit) {
    return mongo.find(Query.query(criteria).with(Sort.by(Sort.Direction.DESC, "at")).limit(limit),
            Document.class, COLLECTION).stream()
        .map(d -> new ScriptError(d.getString("chatId"), d.getString("scriptId"),
            d.getString("title"), d.getString("message"), d.get("at", Date.class).toInstant()))
        .toList();
  }
}
