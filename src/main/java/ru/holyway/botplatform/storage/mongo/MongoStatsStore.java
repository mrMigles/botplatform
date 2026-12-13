package ru.holyway.botplatform.storage.mongo;

import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.BulkOperations;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import ru.holyway.botplatform.storage.StatDelta;
import ru.holyway.botplatform.storage.StatsStore;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Date;
import java.util.List;

public class MongoStatsStore implements StatsStore {

  static final String COLLECTION = "stats_hourly";

  private final MongoTemplate mongo;

  public MongoStatsStore(MongoTemplate mongo) {
    this.mongo = mongo;
    MongoSupport.ensureIndex(mongo, COLLECTION,
        new Index().on("hour", Sort.Direction.ASC).expire(Duration.ofDays(120)));
  }

  @Override
  public void add(Collection<StatDelta> deltas) {
    if (deltas.isEmpty()) {
      return;
    }
    BulkOperations bulk = mongo.bulkOps(BulkOperations.BulkMode.UNORDERED, COLLECTION);
    for (StatDelta d : deltas) {
      String id = d.hour().getEpochSecond() + "|" + d.chatId() + "|" + d.scriptId();
      bulk.upsert(Query.query(Criteria.where("_id").is(id)), new Update()
          .setOnInsert("hour", Date.from(d.hour()))
          .setOnInsert("chatId", d.chatId())
          .setOnInsert("scriptId", d.scriptId())
          .inc("executions", d.executions())
          .inc("errors", d.errors())
          .inc("totalMillis", d.totalMillis())
          .max("maxMillis", d.maxMillis()));
    }
    bulk.execute();
  }

  @Override
  public List<StatDelta> range(Instant from, Instant to) {
    return mongo.find(Query.query(Criteria.where("hour").gte(Date.from(from)).lt(Date.from(to))),
        Document.class, COLLECTION).stream().map(d -> new StatDelta(
        d.get("hour", Date.class).toInstant(), d.getString("chatId"), d.getString("scriptId"),
        num(d, "executions"), num(d, "errors"), num(d, "totalMillis"), num(d, "maxMillis"))).toList();
  }

  private static long num(Document d, String field) {
    Number n = d.get(field, Number.class);
    return n == null ? 0 : n.longValue();
  }
}
