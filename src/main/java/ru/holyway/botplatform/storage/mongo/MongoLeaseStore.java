package ru.holyway.botplatform.storage.mongo;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import ru.holyway.botplatform.storage.LeaseStore;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;

/**
 * Lease based leader election: the document is taken over only when it is owned by us or has
 * expired. When another live owner holds it, the upsert collides on _id and we stay a follower.
 */
public class MongoLeaseStore implements LeaseStore {

  static final String COLLECTION = "locks";

  private final MongoTemplate mongo;

  public MongoLeaseStore(MongoTemplate mongo) {
    this.mongo = mongo;
  }

  @Override
  public boolean tryAcquire(String name, String owner, Duration ttl) {
    Instant now = Instant.now();
    Query query = Query.query(Criteria.where("_id").is(name).orOperator(
        Criteria.where("owner").is(owner), Criteria.where("expiresAt").lt(Date.from(now))));
    try {
      mongo.upsert(query, new Update().set("owner", owner)
          .set("expiresAt", Date.from(now.plus(ttl))).set("renewedAt", Date.from(now)), COLLECTION);
      return true;
    } catch (DuplicateKeyException e) {
      return false;
    }
  }

  @Override
  public void release(String name, String owner) {
    mongo.remove(Query.query(Criteria.where("_id").is(name).and("owner").is(owner)), COLLECTION);
  }
}
