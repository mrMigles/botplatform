package ru.holyway.botplatform.storage.mongo;

import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import ru.holyway.botplatform.storage.CatalogStore;

import java.util.List;
import java.util.Optional;

public class MongoCatalogStore implements CatalogStore {
  private static final String COLLECTION = "script_catalog";
  private final MongoTemplate mongo;

  public MongoCatalogStore(MongoTemplate mongo) {
    this.mongo = mongo;
    MongoSupport.ensureIndex(mongo, COLLECTION, new Index().on("personal", Sort.Direction.ASC)
        .on("author", Sort.Direction.ASC));
  }

  public List<Entry> visible(long user) {
    Query query = Query.query(new Criteria().orOperator(Criteria.where("personal").is(false),
        Criteria.where("personal").is(true).and("author").is(user)));
    query.fields().exclude("source");
    return mongo.find(query, Entry.class, COLLECTION);
  }

  public Optional<Entry> find(String id) {
    return Optional.ofNullable(mongo.findById(id, Entry.class, COLLECTION));
  }

  public void save(Entry entry) {
    mongo.save(entry, COLLECTION);
  }

  public void delete(String id) {
    mongo.remove(Query.query(Criteria.where("_id").is(id)), COLLECTION);
  }

  public boolean seeded() {
    return mongo.findById("examples", Document.class, "catalog_metadata") != null;
  }

  public void markSeeded() {
    mongo.save(new Document("_id", "examples"), "catalog_metadata");
  }
}
