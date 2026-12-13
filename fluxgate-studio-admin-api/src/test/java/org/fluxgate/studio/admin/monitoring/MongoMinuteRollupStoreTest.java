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
  void shortOverviewServesBeforeTheDayIsCoveredAndRecoversTheRecentListWhenReady() {
    event(START + 60500, "active", false);
    event(START - 3600000, "older", true);
    var rules = mock(RuleService.class);
    when(rules.getAllRules()).thenReturn(List.of());
    var properties =
        new MonitoringProperties(
            "", "events", true, Duration.ZERO, Duration.ofSeconds(5), List.of());
    var service = new MonitoringService(raw, rules, properties, clock, store);
    var range = MonitoringRange.of("5m", null, null, clock.millis());
    assertThatThrownBy(() -> service.overview(range))
        .isInstanceOf(StorageConnectionException.class);
    for (long at = START - 180000; at < clock.millis(); at += 60000)
      store.recompute(at, clock.millis());
    var response = service.overview(range);
    assertThat(response.total()).isEqualTo(1);
    assertThat(response.ruleSets()).extracting(RuleSetSummary::ruleSetId).containsExactly("active");
    assertThatThrownBy(
            () -> service.overview(MonitoringRange.of("24h", null, null, clock.millis())))
        .isInstanceOf(StorageConnectionException.class);
    for (long at = clock.millis() - 86400000; at < range.from(); at += 60000)
      db.getCollection(MongoMinuteRollupStore.COLLECTION).insertOne(marker(at));
    store.recompute(START - 3600000, clock.millis());
    var full = service.overview(range);
    assertThat(full)
        .isEqualTo(new MonitoringService(raw, rules, properties, clock).overview(range));
    assertThat(full.ruleSets())
        .extracting(RuleSetSummary::ruleSetId)
        .containsExactly("active", "older");
    assertThat(store.recentRuleSets(START - 3600000, START, 2))
        .containsEntry("older", START - 3600000);
    assertThatThrownBy(() -> store.recentRuleSets(START - 3600000, clock.millis(), 1))
        .isInstanceOf(StorageConnectionException.class)
        .hasMessageContaining("limit");
  }

  @Test
  void boundaryGraceMatchesRawForEveryOverviewAndTimeseriesIncludingPartialSeconds() {
    long now = START + 120005;
    var boundaryClock = Clock.fixed(Instant.ofEpochMilli(now), ZoneOffset.UTC);
    var boundary =
        new MongoMinuteRollupStore(db, "events", Duration.ofSeconds(5), boundaryClock, raw);
    List<Document> markers = new ArrayList<>();
    for (long at = START + 120000 - 86400000 - 60000; at < START + 60000; at += 60000)
      markers.add(marker(at));
    db.getCollection(MongoMinuteRollupStore.COLLECTION).insertMany(markers);
    for (long at :
        List.of(
            START - 179995L,
            START + 59999L,
            START + 60000L,
            START + 60004L,
            START + 60005L,
            START + 61001L,
            START + 119999L,
            START + 120000L,
            now - 1,
            now)) event(at, "a", at % 2 == 0);
    boundary.recompute(START - 180000, now);
    boundary.recompute(START, now);
    boundary.recompute(START + 60000, now);
    db.getCollection(MongoMinuteRollupStore.COLLECTION)
        .deleteOne(new Document("_id", marker(START + 60000).get("_id")));
    event(START + 61002L, "a", false);
    var rules = mock(RuleService.class);
    when(rules.getAllRules()).thenReturn(List.of());
    var properties =
        new MonitoringProperties(
            "", "events", true, Duration.ZERO, Duration.ofSeconds(5), List.of());
    var before = new MonitoringService(raw, rules, properties, boundaryClock);
    var after = new MonitoringService(raw, rules, properties, boundaryClock, boundary);
    for (String window : List.of("5m", "1h", "24h")) {
      var range = MonitoringRange.of(window, null, null, now);
      assertThat(after.overview(range)).isEqualTo(before.overview(range));
      assertThat(after.timeseries(range, null)).isEqualTo(before.timeseries(range, null));
    }
    long from = START + 123, to = START + 119876;
    assertThat(boundary.activityByRuleSet(from, to, null))
        .isEqualTo(raw.activityByRuleSet(from, to, null));
    assertThat(boundary.buckets(from, to, 25123, null, null))
        .isEqualTo(raw.buckets(from, to, 25123, null, null));
    assertThat(boundary.bucketsByRuleSet(from, to, 25123))
        .isEqualTo(raw.bucketsByRuleSet(from, to, 25123));
  }

  @Test
  void graceDoesNotServeColdStartsOlderGapsOrMissingMinutesAfterTheDeadline() {
    long cut = START + 120000;
    var during =
        new MongoMinuteRollupStore(
            db,
            "events",
            Duration.ofSeconds(5),
            Clock.fixed(Instant.ofEpochMilli(cut + 14999), ZoneOffset.UTC),
            raw);
    assertThatThrownBy(() -> during.activityByRuleSet(cut - 60000, cut, null))
        .isInstanceOf(StorageConnectionException.class)
        .hasMessageContaining("warming");
    store.recompute(START, cut);
    assertThatCode(() -> during.activityByRuleSet(START, cut, null)).doesNotThrowAnyException();
    assertThatCode(() -> during.activityByRuleSet(START + 60000, cut, null))
        .doesNotThrowAnyException();
    assertThatThrownBy(() -> during.activityByRuleSet(START - 60000, cut, null))
        .isInstanceOf(StorageConnectionException.class)
        .hasMessageContaining("warming");
    var expired =
        new MongoMinuteRollupStore(
            db,
            "events",
            Duration.ofSeconds(5),
            Clock.fixed(Instant.ofEpochMilli(cut + 15000), ZoneOffset.UTC),
            raw);
    assertThatThrownBy(() -> expired.activityByRuleSet(START, cut, null))
        .isInstanceOf(StorageConnectionException.class)
        .hasMessageContaining("warming");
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
