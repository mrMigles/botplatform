package ru.holyway.botplatform.storage.mongo;

import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import ru.holyway.botplatform.storage.AiRequest;
import ru.holyway.botplatform.storage.AiRequestStore;
import ru.holyway.botplatform.storage.Ids;

import java.time.Instant;
import java.util.Date;
import java.util.List;

public class MongoAiRequestStore implements AiRequestStore {

  static final String COLLECTION = "ai_requests";

  private final MongoTemplate mongo;

  public MongoAiRequestStore(MongoTemplate mongo) {
    this.mongo = mongo;
    MongoSupport.ensureIndex(mongo, COLLECTION,
        new Index().on("userId", Sort.Direction.ASC).on("createdAt", Sort.Direction.DESC));
    MongoSupport.ensureIndex(mongo, COLLECTION,
        new Index().on("chatId", Sort.Direction.ASC).on("createdAt", Sort.Direction.DESC));
  }

  @Override
  public AiRequest insert(AiRequest r) {
    AiRequest stored = r.id() != null ? r : new AiRequest(Ids.newId(), r.chatId(), r.userId(),
        r.prompt(), r.status(), r.feature(), r.details(), r.iterations(), r.createdAt(),
        r.finishedAt());
    mongo.insert(toDocument(stored), COLLECTION);
    return stored;
  }

  @Override
  public java.util.Optional<AiRequest> findById(String id) {
    return java.util.Optional.ofNullable(mongo.findById(id, Document.class, COLLECTION))
        .map(MongoAiRequestStore::fromDocument);
  }

  @Override
  public void update(AiRequest r) {
    mongo.findAndReplace(Query.query(Criteria.where("_id").is(r.id())), toDocument(r), COLLECTION);
  }

  @Override
  public long countByUserSince(long userId, Instant since) {
    return mongo.count(Query.query(Criteria.where("userId").is(userId)
        .and("createdAt").gte(Date.from(since)).and("status").ne(AiRequest.REJECTED)), COLLECTION);
  }

  @Override
  public long countByChatSince(String chatId, Instant since) {
    return mongo.count(Query.query(Criteria.where("chatId").is(chatId)
        .and("createdAt").gte(Date.from(since)).and("status").ne(AiRequest.REJECTED)), COLLECTION);
  }

  @Override
  public List<AiRequest> since(Instant since) {
    return mongo.find(Query.query(Criteria.where("createdAt").gte(Date.from(since))),
        Document.class, COLLECTION).stream().map(MongoAiRequestStore::fromDocument).toList();
  }

  private static Document toDocument(AiRequest r) {
    return new Document("_id", r.id()).append("chatId", r.chatId()).append("userId", r.userId())
        .append("prompt", r.prompt()).append("status", r.status()).append("feature", r.feature())
        .append("details", r.details()).append("iterations", r.iterations())
        .append("createdAt", MongoSupport.date(r.createdAt()))
        .append("finishedAt", MongoSupport.date(r.finishedAt()));
  }

  private static AiRequest fromDocument(Document d) {
    Number user = d.get("userId", Number.class);
    Number iterations = d.get("iterations", Number.class);
    return new AiRequest(d.getString("_id"), d.getString("chatId"),
        user == null ? 0 : user.longValue(), d.getString("prompt"), d.getString("status"),
        d.getString("feature"), d.getString("details"),
        iterations == null ? 0 : iterations.intValue(),
        MongoSupport.instant(d.get("createdAt", Date.class)),
        MongoSupport.instant(d.get("finishedAt", Date.class)));
  }
}
