package org.fluxgate.studio.admin.monitoring;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.mongodb.client.FindIterable;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.fluxgate.studio.admin.controller.PrivateRejectedKeysController;
import org.fluxgate.studio.admin.exception.StorageConnectionException;
import org.fluxgate.studio.admin.service.RuleService;
import org.junit.jupiter.api.Test;

class OfficialLiveFollowupsTest {
  static final long CUT = 1794600000000L;
  static final long MINUTE = 60000;
  static final String SECRET = "test-only-fingerprint-secret-32-characters";

  @Test
  void shortOverviewsDoNotRequireDayCoverageAndDayStillRequiresItsOwnCoverage() {
    var raw = mock(MongoEventStore.class);
    var minute = mock(MongoMinuteRollupStore.class);
    var rules = mock(RuleService.class);
    when(rules.getAllRules()).thenReturn(List.of(LivePrivacyTest.rule("cfg", "PER_USER", "cfg")));
    when(minute.activityByRuleSet(anyLong(), anyLong(), isNull()))
        .thenAnswer(
            call -> {
              long from = call.getArgument(0), to = call.getArgument(1);
              if (to - from == 86400000) throw warming();
              return List.of(new RuleSetActivity("active", 7, 2, CUT - 1));
            });
    var service = new MonitoringService(raw, rules, properties(), fixed(CUT), minute);
    for (String window : List.of("5m", "15m", "1h", "6h")) {
      var response = service.overview(MonitoringRange.of(window, null, null, CUT));
      assertThat(response.total()).isEqualTo(7);
      assertThat(response.rejected()).isEqualTo(2);
      assertThat(response.ruleSets())
          .extracting(RuleSetSummary::ruleSetId)
          .containsExactly("active", "cfg");
      assertThat(response.ruleSets().getFirst().lastDecisionAt()).isEqualTo(CUT - 1);
      assertThat(response.ruleSets().getLast().lastDecisionAt()).isNull();
    }
    assertThatThrownBy(() -> service.overview(MonitoringRange.of("24h", null, null, CUT)))
        .isInstanceOf(StorageConnectionException.class);
  }

  @Test
  void labelsDependOnlyOnKindAndFingerprintsStillSeparateClients() {
    var privacy = new LivePrivacy(SECRET);
    for (var scope : Map.of("PER_IP", "ip", "PER_USER", "user", "PER_API_KEY", "key").entrySet()) {
      var rule = LivePrivacyTest.rule("r", scope.getKey(), "a");
      var first = privacy.identify(event("203.0.113.42", "private-user", "private-api-key"), rule);
      var second = privacy.identify(event("203.0.113.43", "other-user", "other-api-key"), rule);
      assertThat(first.label()).isEqualTo(scope.getValue() + ":masked").isEqualTo(second.label());
      assertThat(first.k()).isNotEqualTo(second.k());
    }
    assertThat(
            privacy.identify(event("", "", ""), LivePrivacyTest.rule("r", "GLOBAL", "a")).label())
        .isEqualTo("global");
    assertThat(privacy.identify(new Document(), null).label()).isEqualTo("unknown");
    assertThat(privacy.fingerprint("a", "shared", "ip", "203.0.113.42"))
        .isEqualTo("ip#0826721bb4451b6d1beab24f");
  }

  @Test
  void storedLabelsCannotReturnOldFragmentsOrLabelsOfAnotherKind() {
    List<Document> keys = new ArrayList<>();
    for (String kind : List.of("ip", "user", "key", "global", "unknown", "invalid"))
      for (String label :
          List.of("203.0.113.x", "user:pr****er", "key:ab****yz", "global", "unknown"))
        keys.add(
            new Document("k", "ip#0826721bb4451b6d1beab24f")
                .append("kind", kind)
                .append("label", label)
                .append("allowed", 1L));
    var window = LiveTrafficResponse.window(new Document("keys", keys));
    assertThat(window.keys()).hasSize(keys.size());
    assertThat(window.keys())
        .allSatisfy(
            key ->
                assertThat(key.label())
                    .isEqualTo(
                        switch (key.kind()) {
                          case "ip", "user", "key" -> key.kind() + ":masked";
                          case "global" -> "global";
                          default -> "unknown";
                        }));
    assertThat(window.keys()).allMatch(key -> key.k().equals("ip#0826721bb4451b6d1beab24f"));
  }

  @Test
  void privateRankingFullyMasksKeysWithoutChangingFingerprints() {
    var service = mock(MonitoringService.class);
    when(service.topRejected(any(), isNull(), eq(20), eq(true)))
        .thenReturn(
            List.of(
                new RejectedKeyResponse("a", "private-user", false, 3, CUT - 1),
                new RejectedKeyResponse("a", "other-user", false, 2, CUT - 2)));
    var controller =
        new PrivateRejectedKeysController(
            service, fixed(CUT), new LiveRollupProperties(true, SECRET));
    var rows = controller.rejected("1h", null, null, null, 20);
    assertThat(rows)
        .extracting(PrivateRejectedKeysController.PrivateRejectedKey::key)
        .containsExactly("****", "****");
    assertThat(rows.getFirst().k())
        .isEqualTo(new LivePrivacy(SECRET).rejectedFingerprint("a", "private-user"));
    assertThat(rows.getFirst().k()).isNotEqualTo(rows.getLast().k());
  }

  @Test
  void boundaryReadsUseRawForOnlyTheMissingMinuteAndNeverDoubleCountPartialRollups() {
    var fixture = new Reads(5000);
    fixture.covered(CUT - 2 * MINUTE);
    fixture.cell(CUT - 2 * MINUTE, CUT - 2 * MINUTE + 1000, 2);
    fixture.cell(CUT - MINUTE, CUT - MINUTE + 1000, 999);
    when(fixture.raw.activityByRuleSet(CUT - MINUTE, CUT + 5000, null))
        .thenReturn(List.of(new RuleSetActivity("a", 5, 3, CUT + 4000)));
    when(fixture.raw.buckets(CUT - MINUTE, CUT + 5000, MINUTE, null, null))
        .thenReturn(List.of(new Bucket(CUT - MINUTE, 1, 2), new Bucket(CUT, 1, 1)));
    when(fixture.raw.bucketsByRuleSet(CUT - MINUTE, CUT + 5000, MINUTE))
        .thenReturn(Map.of("a", List.of(new Bucket(CUT - MINUTE, 1, 2), new Bucket(CUT, 1, 1))));
    assertThat(fixture.store.activityByRuleSet(CUT - 2 * MINUTE, CUT + 5000, null))
        .containsExactly(new RuleSetActivity("a", 7, 3, CUT + 4000));
    assertThat(fixture.store.buckets(CUT - 2 * MINUTE, CUT + 5000, MINUTE, null, null))
        .containsExactly(
            new Bucket(CUT - 2 * MINUTE, 2, 0),
            new Bucket(CUT - MINUTE, 1, 2),
            new Bucket(CUT, 1, 1));
    assertThat(fixture.store.bucketsByRuleSet(CUT - 2 * MINUTE, CUT + 5000, MINUTE).get("a"))
        .containsExactly(
            new Bucket(CUT - 2 * MINUTE, 2, 0),
            new Bucket(CUT - MINUTE, 1, 2),
            new Bucket(CUT, 1, 1));
    verify(fixture.raw).activityByRuleSet(CUT - MINUTE, CUT + 5000, null);
  }

  @Test
  void graceExpiresAtFifteenSecondsWithoutCachedFallback() {
    var fixture = new Reads(14999);
    fixture.covered(CUT - 2 * MINUTE);
    assertThatCode(() -> fixture.store.activityByRuleSet(CUT - 2 * MINUTE, CUT, null))
        .doesNotThrowAnyException();
    fixture.now.set(CUT + 15000);
    assertThatThrownBy(() -> fixture.store.activityByRuleSet(CUT - 2 * MINUTE, CUT, null))
        .isInstanceOf(StorageConnectionException.class)
        .hasMessageContaining("warming");
  }

  @Test
  void firstStartAndOlderGapsStillWarmDuringGrace() {
    var cold = new Reads(1);
    assertThatThrownBy(() -> cold.store.activityByRuleSet(CUT - MINUTE, CUT, null))
        .isInstanceOf(StorageConnectionException.class)
        .hasMessageContaining("warming");
    var gap = new Reads(5000);
    gap.covered(CUT - 3 * MINUTE);
    assertThatThrownBy(() -> gap.store.activityByRuleSet(CUT - 3 * MINUTE, CUT, null))
        .isInstanceOf(StorageConnectionException.class)
        .hasMessageContaining("warming");
    verifyNoInteractions(cold.raw, gap.raw);
  }

  @Test
  void publishedCoverageImmediatelyReplacesTheGraceRead() {
    var fixture = new Reads(1000);
    fixture.covered(CUT - 2 * MINUTE);
    fixture.store.activityByRuleSet(CUT - 2 * MINUTE, CUT, null);
    fixture.covered(CUT - MINUTE);
    fixture.cell(CUT - MINUTE, CUT - 1, 3);
    clearInvocations(fixture.raw);
    assertThat(fixture.store.activityByRuleSet(CUT - 2 * MINUTE, CUT, null))
        .containsExactly(new RuleSetActivity("a", 3, 0, CUT - 1));
    verifyNoInteractions(fixture.raw);
  }

  static MonitoringProperties properties() {
    return new MonitoringProperties(
        "", "events", true, Duration.ZERO, Duration.ofSeconds(5), List.of());
  }

  static Clock fixed(long now) {
    return Clock.fixed(Instant.ofEpochMilli(now), ZoneOffset.UTC);
  }

  static StorageConnectionException warming() {
    return new StorageConnectionException(
        "MongoDB", "minute rollups are warming for this range. Retry shortly");
  }

  static Document event(String ip, String user, String key) {
    return new Document("ruleId", "r")
        .append("clientIp", ip)
        .append("userId", user)
        .append("apiKey", key);
  }

  @SuppressWarnings("unchecked")
  static final class Reads {
    final AtomicLong now;
    final List<Document> docs = new ArrayList<>();
    final MongoEventStore raw = mock(MongoEventStore.class);
    final MongoMinuteRollupStore store;

    Reads(long afterBoundary) {
      now = new AtomicLong(CUT + afterBoundary);
      var clock = mock(Clock.class);
      when(clock.millis()).thenAnswer(ignored -> now.get());
      when(clock.instant()).thenAnswer(ignored -> Instant.ofEpochMilli(now.get()));
      var database = mock(MongoDatabase.class);
      MongoCollection<Document> collection = mock(MongoCollection.class);
      FindIterable<Document> find = mock(FindIterable.class, RETURNS_SELF);
      when(database.getCollection(MongoMinuteRollupStore.COLLECTION)).thenReturn(collection);
      when(collection.find(any(Bson.class))).thenReturn(find);
      when(find.into(any()))
          .thenAnswer(
              call -> {
                List<Document> target = call.getArgument(0);
                target.addAll(docs);
                return target;
              });
      store = new MongoMinuteRollupStore(database, "events", Duration.ofSeconds(5), clock, raw);
    }

    void covered(long minute) {
      docs.add(
          new Document("schemaVersion", 1).append("coverage", true).append("windowStart", minute));
    }

    void cell(long minute, long at, long total) {
      docs.add(
          new Document("schemaVersion", 1)
              .append("windowStart", minute)
              .append("ruleSetId", "a")
              .append(
                  "cells",
                  List.of(
                      new Document("at", at)
                          .append("total", total)
                          .append("allowed", total)
                          .append("rejected", 0L)
                          .append("lastAt", at))));
    }
  }
}
