package ru.holyway.botplatform.storage.mongo;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.IndexDefinition;

import java.time.Instant;
import java.util.Date;

final class MongoSupport {

  private static final Logger LOGGER = LoggerFactory.getLogger(MongoSupport.class);

  private MongoSupport() {
  }

  /** Index creation must never prevent the bot from starting. */
  static void ensureIndex(MongoTemplate mongo, String collection, IndexDefinition index) {
    try {
      mongo.indexOps(collection).ensureIndex(index);
    } catch (Exception e) {
      LOGGER.warn("Could not ensure index {} on {}: {}", index.getIndexKeys(), collection,
          e.getMessage());
    }
  }

  static Date date(Instant instant) {
    return instant == null ? null : Date.from(instant);
  }

  static Instant instant(Date date) {
    return date == null ? null : date.toInstant();
  }

  static String id(String scope, String key) {
    return scope + "|" + key;
  }
}
