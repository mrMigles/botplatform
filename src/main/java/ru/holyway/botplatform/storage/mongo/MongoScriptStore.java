package ru.holyway.botplatform.storage.mongo;

import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import ru.holyway.botplatform.storage.Ids;
import ru.holyway.botplatform.storage.ScriptRecord;
import ru.holyway.botplatform.storage.ScriptStore;

import java.time.Duration;
import java.util.Date;
import java.util.List;
import java.util.Optional;

public class MongoScriptStore implements ScriptStore {

  static final String COLLECTION = "scripts";
  private static final Sort ORDER = Sort.by("createdAt", "_id");

  private static final String SHARES = "script_shares";
  private static final String TRASH = "script_trash";
  private static final String MESSAGES = "script_origins";
  private final MongoTemplate mongo;

  public MongoScriptStore(MongoTemplate mongo) {
    this.mongo = mongo;
    for (String collection : List.of(SHARES, TRASH)) {
      MongoSupport.ensureIndex(mongo, collection,
          new Index().on("at", Sort.Direction.ASC).expire(Duration.ofDays(30)));
    }
    MongoSupport.ensureIndex(mongo, TRASH, new Index().on("script.chatId", Sort.Direction.ASC));
    MongoSupport.ensureIndex(mongo, COLLECTION, new Index().on("chatId", Sort.Direction.ASC));
  }

  @Override
  public List<ScriptRecord> findAll() {
    return mongo.find(new Query().with(ORDER), Document.class, COLLECTION).stream()
        .map(MongoScriptStore::fromDocument).toList();
  }

  @Override
  public List<ScriptRecord> findByChat(String chatId) {
    return mongo.find(Query.query(Criteria.where("chatId").is(chatId)).with(ORDER), Document.class,
        COLLECTION).stream().map(MongoScriptStore::fromDocument).toList();
  }

  @Override
  public Optional<ScriptRecord> findById(String id) {
    return Optional.ofNullable(mongo.findById(id, Document.class, COLLECTION))
        .map(MongoScriptStore::fromDocument);
  }

  @Override
  public ScriptRecord insert(ScriptRecord record) {
    ScriptRecord stored = record.id() == null ? record.withId(Ids.newId()) : record;
    mongo.insert(toDocument(stored), COLLECTION);
    return stored;
  }

  @Override
  public void update(ScriptRecord record) {
    mongo.findAndReplace(Query.query(Criteria.where("_id").is(record.id())), toDocument(record),
        COLLECTION);
  }

  @Override
  public boolean delete(String id) {
    mongo.remove(Query.query(Criteria.where("_id").is(id)), MESSAGES);
    return mongo.remove(Query.query(Criteria.where("_id").is(id)), COLLECTION)
        .getDeletedCount() > 0;
  }

  @Override
  public long deleteByChat(String chatId) {
    return mongo.remove(Query.query(Criteria.where("chatId").is(chatId)), COLLECTION)
        .getDeletedCount();
  }

  @Override
  public long count() {
    return mongo.getCollection(COLLECTION).countDocuments();
  }

  public void saveShare(Share share) {
    mongo.insert(share, SHARES);
  }

  public Optional<Share> share(String token) {
    return Optional.ofNullable(mongo.findById(token, Share.class, SHARES));
  }

  public void rememberMessage(String id, int messageId) {
    mongo.save(new Document("_id", id).append("messageId", messageId), MESSAGES);
  }

  public Integer originalMessage(String id) {
    Document doc = mongo.findById(id, Document.class, MESSAGES);
    return doc == null ? null : doc.getInteger("messageId");
  }

  public void archive(Deleted entry) {
    mongo.save(entry, TRASH);
  }

  public List<Deleted> trash(String chatId) {
    return mongo.find(Query.query(Criteria.where("script.chatId").is(chatId)), Deleted.class, TRASH);
  }

  public void forget(String id) {
    mongo.remove(Query.query(Criteria.where("_id").is(id)), TRASH);
  }

  static Document toDocument(ScriptRecord r) {
    return new Document("_id", r.id())
        .append("chatId", r.chatId())
        .append("engine", r.engine())
        .append("source", r.source())
        .append("ownerId", r.ownerId())
        .append("feature", r.feature())
        .append("name", r.name())
        .append("enabled", r.enabled())
        .append("origin", r.origin())
        .append("createdAt", MongoSupport.date(r.createdAt()))
        .append("updatedAt", MongoSupport.date(r.updatedAt()));
  }

  static ScriptRecord fromDocument(Document d) {
    Number owner = d.get("ownerId", Number.class);
    return new ScriptRecord(
        d.getString("_id"),
        d.getString("chatId"),
        d.getString("engine"),
        d.getString("source"),
        owner == null ? 0 : owner.longValue(),
        d.getString("feature"),
        d.getString("name"),
        d.get("enabled") == null || d.getBoolean("enabled"),
        d.getString("origin"),
        MongoSupport.instant(d.get("createdAt", Date.class)),
        MongoSupport.instant(d.get("updatedAt", Date.class)));
  }
}
