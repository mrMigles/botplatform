package ru.holyway.botplatform.storage.mongo;

import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import ru.holyway.botplatform.storage.SecretStore;

import java.util.Date;
import java.util.Map;
import java.util.TreeMap;

public class MongoSecretStore implements SecretStore {

  static final String COLLECTION = "secrets";

  private final MongoTemplate mongo;

  public MongoSecretStore(MongoTemplate mongo) {
    this.mongo = mongo;
    MongoSupport.ensureIndex(mongo, COLLECTION, new Index().on("scope", Sort.Direction.ASC));
  }

  @Override
  public String get(String scope, String key) {
    Document d = mongo.findById(MongoSupport.id(scope, key), Document.class, COLLECTION);
    return d == null ? null : d.getString("value");
  }

  @Override
  public void put(String scope, String key, String value) {
    Query query = Query.query(Criteria.where("_id").is(MongoSupport.id(scope, key)));
    if (value == null) {
      mongo.remove(query, COLLECTION);
    } else {
      mongo.upsert(query, new Update().set("scope", scope).set("key", key).set("value", value)
          .set("updatedAt", new Date()), COLLECTION);
    }
  }

  @Override
  public Map<String, String> list(String scope) {
    Map<String, String> result = new TreeMap<>();
    mongo.find(Query.query(Criteria.where("scope").is(scope)), Document.class, COLLECTION)
        .forEach(d -> result.put(d.getString("key"), d.getString("value")));
    return result;
  }
}
