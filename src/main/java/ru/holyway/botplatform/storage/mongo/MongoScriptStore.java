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

import java.util.Date;
import java.util.List;
import java.util.Optional;

public class MongoScriptStore implements ScriptStore {

  static final String COLLECTION = "scripts";
  private static final Sort ORDER = Sort.by("createdAt", "_id");

  private final MongoTemplate mongo;

  public MongoScriptStore(MongoTemplate mongo) {
    this.mongo = mongo;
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
