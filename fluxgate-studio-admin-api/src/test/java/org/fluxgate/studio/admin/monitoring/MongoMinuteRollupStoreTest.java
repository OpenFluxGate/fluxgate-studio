package org.fluxgate.studio.admin.monitoring;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.fluxgate.studio.admin.exception.StorageConnectionException;
import org.fluxgate.studio.admin.service.RuleService;
import org.junit.jupiter.api.*;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class MongoMinuteRollupStoreTest {
  @Container static final MongoDBContainer MONGO = new MongoDBContainer("mongo:7.0");
  static final long START = 1794600000000L;
  MongoClient client;
  MongoDatabase db;
  MongoEventStore raw;
  MongoMinuteRollupStore store;
  Clock clock;

  @BeforeEach
  void setUp() {
    client = MongoClients.create(MONGO.getReplicaSetUrl());
    db = client.getDatabase("minute_test");
    db.drop();
    clock = Clock.fixed(Instant.ofEpochMilli(START + 120000), ZoneOffset.UTC);
    raw = spy(new MongoEventStore(db.getCollection("events"), Duration.ofSeconds(5)));
    store = new MongoMinuteRollupStore(db, "events", Duration.ofSeconds(5), clock, raw);
    store.ensureIndexes();
  }

  @AfterEach
  void close() {
    client.close();
  }

  void event(long at, String set, boolean allowed) {
    db.getCollection("events")
        .insertOne(
            new Document("timestamp", at)
                .append("ruleSetId", set)
                .append("allowed", allowed)
                .append("clientIp", "203.0.113.42")
                .append("userId", "private-user"));
  }

  void seed() {
    for (long offset :
        List.of(
            0L, 99L, 123L, 1000L, 25122L, 25123L, 25999L, 59999L, 60000L, 90000L, 119875L,
            119876L)) {
      event(START + offset, "a", offset % 2 == 0);
      event(START + offset, "b", offset % 3 == 0);
    }
    event(START + 15000, null, false);
    store.recompute(START, clock.millis());
    store.recompute(START + 60000, clock.millis());
  }

  @Test
  void preservesTotalsAndLastSeenAcrossMillisecondBoundariesAndLateWrites() {
    seed();
    long from = START + 123, to = START + 119876;
    assertThat(byId(store.activityByRuleSet(from, to, null)))
        .isEqualTo(byId(raw.activityByRuleSet(from, to, null)));
    assertThat(store.buckets(from, to, 25123, null, null))
        .isEqualTo(raw.buckets(from, to, 25123, null, null));
    assertThat(store.buckets(from, to, 10000, "a", null))
        .isEqualTo(raw.buckets(from, to, 10000, "a", null));
    assertThat(store.bucketsByRuleSet(from, to, 25123))
        .isEqualTo(raw.bucketsByRuleSet(from, to, 25123));
    event(START + 1001, "a", false);
    store.recompute(START, clock.millis());
    var fresh = new MongoMinuteRollupStore(db, "events", Duration.ofSeconds(5), clock, raw);
    assertThat(byId(fresh.activityByRuleSet(from, to, null)))
        .isEqualTo(byId(raw.activityByRuleSet(from, to, null)));
    String storage =
        db.getCollection(MongoMinuteRollupStore.COLLECTION)
            .find()
            .into(new ArrayList<>())
            .toString();
    assertThat(storage).doesNotContain("private-user", "203.0.113.42", "clientIp", "userId");
  }

  @Test
  void readsADayFromRollupsWithoutAnyRawRead() {
    seed();
    List<Document> markers = new ArrayList<>();
    for (long at = START + 120000; at < START + 86400000; at += 60000) markers.add(marker(at));
    db.getCollection(MongoMinuteRollupStore.COLLECTION).insertMany(markers);
    var noRaw = mock(MongoEventStore.class);
    var day =
        new MongoMinuteRollupStore(
            db,
            "events",
            Duration.ofSeconds(5),
            Clock.fixed(Instant.ofEpochMilli(START + 86400000), ZoneOffset.UTC),
            noRaw);
    assertThat(
            day.activityByRuleSet(START, START + 86400000, null).stream()
                .mapToLong(RuleSetActivity::total)
                .sum())
        .isEqualTo(25);
    assertThat(
            day.buckets(START, START + 86400000, 900000, null, null).stream()
                .mapToLong(b -> b.allowed() + b.rejected())
                .sum())
        .isEqualTo(25);
    verifyNoInteractions(noRaw);
  }

  @Test
  void keepsOverviewContractAndPreviousPeriodOnTheMinuteStore() {
    seed();
    List<Document> markers = new ArrayList<>();
    for (long at = START - 86400000; at < START; at += 60000) markers.add(marker(at));
    db.getCollection(MongoMinuteRollupStore.COLLECTION).insertMany(markers);
    var rules = mock(RuleService.class);
    when(rules.getAllRules()).thenReturn(List.of());
    var properties =
        new MonitoringProperties(
            "", "events", true, Duration.ZERO, Duration.ofSeconds(5), List.of());
    var before = new MonitoringService(raw, rules, properties, clock);
    var after = new MonitoringService(raw, rules, properties, clock, store);
    var range = new MonitoringRange("custom", START + 123, START + 119876, 10000);
    assertThat(after.overview(range)).isEqualTo(before.overview(range));
    assertThat(after.timeseries(range, null)).isEqualTo(before.timeseries(range, null));
    var moved = new MonitoringRange("custom", START + 124, START + 119877, 10000);
    assertThat(after.timeseries(moved, null)).isEqualTo(before.timeseries(moved, null));
    assertThat(after.timeseries(moved, null).from()).isEqualTo(START + 124);
  }

  @Test
  void missingCoverageWarmsInTheBackgroundAndCurrentMinuteUsesOnlyABoundedTail() {
    event(START + 120100, "a", false);
    assertThatThrownBy(() -> store.activityByRuleSet(START, START + 60000, null))
        .isInstanceOf(StorageConnectionException.class);
    store.refresh(START + 120200);
    assertThat(store.activityByRuleSet(START, START + 60000, null)).isEmpty();
    assertThat(store.activityByRuleSet(START + 120000, START + 120200, null))
        .containsExactly(new RuleSetActivity("a", 1, 1, START + 120100));
    var docs =
        db.getCollection(MongoMinuteRollupStore.COLLECTION)
            .find(new Document("coverage", true))
            .into(new ArrayList<>());
    assertThat(docs.size()).isBetween(3, 123);
    assertThatThrownBy(
            () ->
                new MongoMinuteRollupStore(null, "events", Duration.ofSeconds(1), clock, raw)
                    .ensureIndexes())
        .isInstanceOf(StorageConnectionException.class);
  }

  @Test
  void preservesActivityTotalsWhenAnOldEventHasNoAllowedFlag() {
    db.getCollection("events")
        .insertOne(new Document("timestamp", START + 1000).append("ruleSetId", "legacy"));
    store.recompute(START, clock.millis());
    assertThat(store.activityByRuleSet(START, START + 60000, null))
        .isEqualTo(raw.activityByRuleSet(START, START + 60000, null));
    assertThat(store.buckets(START, START + 60000, 10000, null, null))
        .isEqualTo(raw.buckets(START, START + 60000, 10000, null, null));
  }

  @Test
  void createsRetentionAndRangeIndexesAndSchedulerContainsFailures() {
    var indexes =
        db.getCollection(MongoMinuteRollupStore.COLLECTION).listIndexes().into(new ArrayList<>());
    assertThat(indexes)
        .anyMatch(
            d -> d.get("expireAfterSeconds") instanceof Number n && n.longValue() == 31 * 86400L);
    assertThat(indexes).anyMatch(d -> "windowStart_1".equals(d.getString("name")));
    var broken = mock(MongoMinuteRollupStore.class);
    doThrow(new IllegalStateException("private")).when(broken).refresh(anyLong());
    assertThatCode(() -> new MinuteRollupScheduler(broken, clock).aggregate())
        .doesNotThrowAnyException();
    verify(broken).refresh(clock.millis());
  }

  private static Document marker(long at) {
    return new Document("_id", new Document("kind", "coverage").append("windowStart", at))
        .append("schemaVersion", 1)
        .append("windowStart", at)
        .append("coverage", true)
        .append("createdAt", new java.util.Date(START + 120000));
  }

  private static Map<String, RuleSetActivity> byId(List<RuleSetActivity> entries) {
    Map<String, RuleSetActivity> result = new java.util.HashMap<>();
    for (var entry : entries) result.put(entry.ruleSetId(), entry);
    return result;
  }
}
