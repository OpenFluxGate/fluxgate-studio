package org.fluxgate.studio.admin.monitoring;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.bson.Document;
import org.junit.jupiter.api.*;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class MongoLiveRollupStoreTest {
  @Container static final MongoDBContainer MONGO = new MongoDBContainer("mongo:7.0");
  static final long START = 1794600000000L;
  MongoClient client;
  MongoDatabase db;
  MongoLiveRollupStore store;

  @BeforeEach
  void setUp() {
    client = MongoClients.create(MONGO.getReplicaSetUrl());
    db = client.getDatabase("studio_live");
    db.drop();
    store =
        new MongoLiveRollupStore(
            db, "events", Duration.ofSeconds(5), new LivePrivacy(LivePrivacyTest.SECRET));
  }

  @AfterEach
  void close() {
    client.close();
  }

  void event(long at, String id, String set, String user, boolean allowed) {
    db.getCollection("events")
        .insertOne(
            new Document("timestamp", at)
                .append("ruleId", id)
                .append("ruleSetId", set)
                .append("clientIp", "203.0.113.42")
                .append("userId", user)
                .append("apiKey", "secret-api-key")
                .append("allowed", allowed)
                .append("remainingTokens", allowed ? 15L : 0L)
                .append("endpoint", "/api/customers/" + user + "?private=203.0.113.42")
                .append("method", "GET"));
  }

  @Test
  void replacementAbsorbsLateWritesAndNeverStoresOrReturnsRawIdentity() throws Exception {
    var rules =
        List.of(
            LivePrivacyTest.rule("ip", "PER_IP", "ip-set"),
            LivePrivacyTest.rule("user", "PER_USER", "user-set"));
    event(START + 1, "ip", "ip-set", "private-user", true);
    event(START + 2, "user", "user-set", "private-user", false);
    event(START + 5000, "user", "user-set", "other-private-user", true);
    store.recompute(START + 10000, rules);
    event(START + 3, "user", "user-set", "private-user", false);
    store.recompute(START + 15000, rules);
    store.recompute(START + 15000, rules);
    LiveTrafficResponse response = store.read(START + 15000);
    assertThat(response.windows().stream().mapToLong(w -> w.allowed() + w.rejected()).sum())
        .isEqualTo(4);
    var user =
        response.windows().stream()
            .filter(w -> w.ruleSetId().equals("user-set") && w.windowStart() == START)
            .findFirst()
            .orElseThrow();
    assertThat(user.rejected()).isEqualTo(2);
    assertThat(user.keys().getFirst().minRemaining()).isZero();
    assertThat(user.keys().getFirst().capacity()).isEqualTo(50);
    assertThat(user.samples()).hasSize(2);
    String storage =
        db.getCollection(MongoLiveRollupStore.COLLECTION).find().into(new ArrayList<>()).toString();
    String json = new ObjectMapper().writeValueAsString(response);
    assertThat(storage + json)
        .doesNotContain(
            "203.0.113.42",
            "private-user",
            "secret-api-key",
            "clientIp",
            "userId",
            "apiKey",
            "?private");
    assertThat(json).contains("203.0.113.x", "user:pr****er");
    assertThat(response.windows()).allMatch(w -> w.windowStart() < START + 15000);
  }

  @Test
  void capsKeysAndSamplesAndPreservesExactOthers() {
    for (int i = 0; i < 125; i++) event(START + i, "r", "a", "customer-" + i, i % 2 == 0);
    store.recompute(START + 5000, List.of(LivePrivacyTest.rule("r", "PER_USER", "a")));
    var window =
        store.read(START + 5000).windows().stream()
            .filter(w -> w.windowStart() == START)
            .findFirst()
            .orElseThrow();
    assertThat(window.keys()).hasSize(20);
    assertThat(window.samples().size()).isLessThanOrEqualTo(100);
    assertThat(
            window.keys().stream().mapToLong(k -> k.allowed() + k.rejected()).sum()
                + window.others().allowed()
                + window.others().rejected())
        .isEqualTo(125);
  }

  @Test
  void selectsStarterPerRuleSetWithoutAddingEventCounts() {
    event(START, "r", "a", "private-user", false);
    event(START, "s", "b", "private-user", true);
    store.recompute(START + 5000, List.of());
    Document first =
        db.getCollection(MongoLiveRollupStore.COLLECTION)
            .find(new Document("ruleSetId", "a").append("windowStart", START))
            .first();
    first.put("_id", "starter-1");
    first.put("source", "starter");
    first.put("instance", "one");
    first.put("allowed", 10L);
    first.put("rejected", 0L);
    db.getCollection(MongoLiveRollupStore.COLLECTION).insertOne(first);
    Document second = new Document(first);
    second.put("_id", "starter-2");
    second.put("instance", "two");
    db.getCollection(MongoLiveRollupStore.COLLECTION).insertOne(second);
    var response = store.read(START + 5000);
    assertThat(response.windows().stream().filter(w -> w.ruleSetId().equals("a")))
        .allMatch(w -> w.source().equals("starter"))
        .hasSize(2);
    assertThat(response.windows().stream().mapToLong(w -> w.allowed() + w.rejected()).sum())
        .isEqualTo(21);
    assertThat(response.windows().stream().filter(w -> w.ruleSetId().equals("b")))
        .allMatch(w -> w.source().equals("events"));
  }

  @Test
  void createsTtlAndWindowIndexes() {
    store.ensureIndexes();
    var indexes =
        db.getCollection(MongoLiveRollupStore.COLLECTION).listIndexes().into(new ArrayList<>());
    assertThat(indexes)
        .anyMatch(d -> d.get("expireAfterSeconds") instanceof Number n && n.longValue() == 86400);
    assertThat(indexes).anyMatch(d -> d.getString("name").equals("windowStart_1_ruleSetId_1"));
  }

  @Test
  void ignoresFutureAndUnsupportedWindowsAndSanitizesForeignProducerLabels() throws Exception {
    event(START, "r", "a", "private-user", true);
    store.recompute(START + 5000, List.of(LivePrivacyTest.rule("r", "PER_USER", "a")));
    Document doc =
        db.getCollection(MongoLiveRollupStore.COLLECTION)
            .find(new Document("windowStart", START))
            .first();
    doc.getList("keys", Document.class).getFirst().put("label", "private-user");
    doc.getList("endpoints", Document.class).getFirst().put("path", "/private-user");
    db.getCollection(MongoLiveRollupStore.COLLECTION)
        .replaceOne(new Document("_id", doc.get("_id")), doc);
    String json = new ObjectMapper().writeValueAsString(store.read(START + 5000));
    assertThat(json).doesNotContain("private-user").contains("user:masked");
    doc.put("_id", "bad-schema");
    doc.put("schemaVersion", 2);
    db.getCollection(MongoLiveRollupStore.COLLECTION).insertOne(doc);
    assertThat(store.read(START + 5000).windows()).hasSize(3);
    assertThatThrownBy(
            () -> new MongoLiveRollupStore(null, "events", Duration.ofSeconds(1), null).read(START))
        .isInstanceOf(org.fluxgate.studio.admin.exception.StorageConnectionException.class);
  }
}
