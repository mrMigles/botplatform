package ru.holyway.botplatform.storage.mongo;

import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import ru.holyway.botplatform.storage.WebAuthStore;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;

public class MongoWebAuthStore implements WebAuthStore {

  static final String TOKENS = "web_tokens";
  static final String SESSIONS = "web_sessions";

  private final MongoTemplate mongo;

  public MongoWebAuthStore(MongoTemplate mongo) {
    this.mongo = mongo;
    MongoSupport.ensureIndex(mongo, TOKENS,
        new Index().on("expiresAt", Sort.Direction.ASC).expire(Duration.ZERO));
    MongoSupport.ensureIndex(mongo, SESSIONS,
        new Index().on("expiresAt", Sort.Direction.ASC).expire(Duration.ZERO));
    MongoSupport.ensureIndex(mongo, SESSIONS, new Index().on("userId", Sort.Direction.ASC));
  }

  @Override
  public void saveToken(String hash, LoginToken token) {
    mongo.insert(new Document("_id", hash).append("userId", token.userId())
        .append("userName", token.userName()).append("chatId", token.chatId())
        .append("redirect", token.redirect())
        .append("expiresAt", Date.from(token.expiresAt())), TOKENS);
  }

  @Override
  public Optional<LoginToken> consumeToken(String hash, Instant now) {
    Document d = mongo.findAndRemove(Query.query(Criteria.where("_id").is(hash)
        .and("expiresAt").gt(Date.from(now))), Document.class, TOKENS);
    if (d == null) {
      return Optional.empty();
    }
    return Optional.of(new LoginToken(((Number) d.get("userId")).longValue(),
        d.getString("userName"), d.getString("chatId"), d.getString("redirect"),
        d.get("expiresAt", Date.class).toInstant()));
  }

  @Override
  public void saveSession(Session s) {
    mongo.save(new Document("_id", s.hash()).append("userId", s.userId())
        .append("userName", s.userName()).append("chats", List.copyOf(s.chats()))
        .append("createdAt", Date.from(s.createdAt()))
        .append("expiresAt", Date.from(s.expiresAt())), SESSIONS);
  }

  @Override
  @SuppressWarnings("unchecked")
  public Optional<Session> findSession(String hash, Instant now) {
    Document d = mongo.findById(hash, Document.class, SESSIONS);
    if (d == null || d.get("expiresAt", Date.class).toInstant().isBefore(now)) {
      return Optional.empty();
    }
    List<String> chats = d.get("chats", List.class);
    return Optional.of(new Session(hash, ((Number) d.get("userId")).longValue(),
        d.getString("userName"), chats == null ? java.util.Set.of() : new HashSet<>(chats),
        d.get("createdAt", Date.class).toInstant(), d.get("expiresAt", Date.class).toInstant()));
  }

  @Override
  public void addChat(String hash, String chatId) {
    mongo.updateFirst(Query.query(Criteria.where("_id").is(hash)),
        new Update().addToSet("chats", chatId), SESSIONS);
  }

  @Override
  public void deleteSession(String hash) {
    mongo.remove(Query.query(Criteria.where("_id").is(hash)), SESSIONS);
  }

  @Override
  public long deleteUserSessions(long userId) {
    return mongo.remove(Query.query(Criteria.where("userId").is(userId)), SESSIONS)
        .getDeletedCount();
  }
}
