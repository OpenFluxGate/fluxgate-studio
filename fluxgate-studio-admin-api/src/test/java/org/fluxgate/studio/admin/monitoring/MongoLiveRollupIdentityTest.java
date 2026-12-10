package org.fluxgate.studio.admin.monitoring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.mongodb.client.AggregateIterable;
import com.mongodb.client.FindIterable;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoCursor;
import com.mongodb.client.MongoDatabase;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.fluxgate.studio.admin.dto.response.RuleResponse;
import org.junit.jupiter.api.Test;

class MongoLiveRollupIdentityTest {
  private final LivePrivacy privacy = new LivePrivacy(LivePrivacyTest.SECRET);

  @Test
  void duplicateRuleIdsResolveWithinTheirSetInEitherOrder() {
    RuleResponse ip = LivePrivacyTest.rule("shared", "PER_IP", "a");
    RuleResponse user = LivePrivacyTest.rule("shared", "PER_USER", "b");
    Document event = event("a");
    Document forward = keyFor(recompute(event, List.of(ip, user)), "a");
    Document reverse = keyFor(recompute(event, List.of(user, ip)), "a");
    assertThat(forward).isEqualTo(reverse);
    assertThat(forward.getString("kind")).isEqualTo("ip");
    assertThat(forward.getString("k")).isEqualTo(privacy.identify(event, ip).k());
    assertThat(forward.get("capacity")).isEqualTo(50L);
  }

  @Test
  void sameIdAndScopeInDifferentSetsRemainSeparateInEitherRuleAndEventOrder() {
    RuleResponse a = LivePrivacyTest.rule("shared", "PER_IP", "a");
    RuleResponse b = LivePrivacyTest.rule("shared", "PER_IP", "b");
    List<Document> forward = recompute(List.of(event("a"), event("b")), List.of(a, b));
    List<Document> reverse = recompute(List.of(event("b"), event("a")), List.of(b, a));
    Document keyA = keyFor(forward, "a");
    Document keyB = keyFor(forward, "b");
    assertThat(keyA).isEqualTo(keyFor(reverse, "a"));
    assertThat(keyB).isEqualTo(keyFor(reverse, "b"));
    assertThat(keyA.getString("k")).isNotEqualTo(keyB.getString("k"));
    assertThat(keyA.getString("k")).isEqualTo(privacy.identify(event("a"), a).k());
    assertThat(keyB.getString("k")).isEqualTo(privacy.identify(event("b"), b).k());
    assertThat(keyA.getLong("allowed")).isEqualTo(1L);
    assertThat(keyB.getLong("allowed")).isEqualTo(1L);
  }

  @Test
  void aNullRuleSetStillResolvesAsDefaultWithoutAnIdOnlyFallback() {
    RuleResponse ip = LivePrivacyTest.rule("shared", "PER_IP", null);
    RuleResponse user = LivePrivacyTest.rule("shared", "PER_USER", "b");
    Document forward = keyFor(recompute(event("default"), List.of(ip, user)), "default");
    Document reverse = keyFor(recompute(event("default"), List.of(user, ip)), "default");
    assertThat(forward).isEqualTo(reverse);
    assertThat(forward.getString("kind")).isEqualTo("ip");
  }

  @Test
  void anotherSetsRuleCannotSupplyScopeToAnUnknownSet() {
    Document key =
        keyFor(
            recompute(event("missing"), List.of(LivePrivacyTest.rule("shared", "PER_IP", "a"))),
            "missing");
    assertThat(key.getString("kind")).isEqualTo("unknown");
    assertThat(key.get("capacity")).isNull();
  }

  @Test
  void aMissingEventSetRetainsTheUnassignedWindow() {
    List<Document> windows =
        recompute(event(null), List.of(LivePrivacyTest.rule("shared", "PER_IP", null)));
    assertThat(keyFor(windows, "unassigned").getString("kind")).isEqualTo("unknown");
    assertThat(windows.stream().filter(d -> "default".equals(d.getString("ruleSetId"))))
        .allMatch(d -> d.getList("keys", Document.class).isEmpty());
  }

  private Document event(String set) {
    return new Document("timestamp", 1794600000001L)
        .append("ruleId", "shared")
        .append("ruleSetId", set)
        .append("clientIp", "203.0.113.42")
        .append("userId", "different-user")
        .append("allowed", true);
  }

  private Document keyFor(List<Document> windows, String set) {
    return windows.stream()
        .filter(d -> set.equals(d.getString("ruleSetId")))
        .findFirst()
        .orElseThrow()
        .getList("keys", Document.class)
        .getFirst();
  }

  @SuppressWarnings("unchecked")
  private List<Document> recompute(Document event, List<RuleResponse> rules) {
    return recompute(List.of(event), rules);
  }

  @SuppressWarnings("unchecked")
  private List<Document> recompute(List<Document> input, List<RuleResponse> rules) {
    MongoDatabase db = mock(MongoDatabase.class);
    MongoCollection<Document> events = mock(MongoCollection.class);
    MongoCollection<Document> windows = mock(MongoCollection.class);
    FindIterable<Document> raw = mock(FindIterable.class, RETURNS_SELF);
    FindIterable<Document> old = mock(FindIterable.class, RETURNS_SELF);
    when(db.getCollection("events")).thenReturn(events);
    when(db.getCollection(MongoLiveRollupStore.COLLECTION)).thenReturn(windows);
    when(events.find(any(Bson.class))).thenReturn(raw);
    when(windows.find(any(Bson.class))).thenReturn(old);
    when(old.iterator())
        .thenAnswer(
            ignored -> {
              MongoCursor<Document> cursor = mock(MongoCursor.class);
              when(cursor.hasNext()).thenReturn(false);
              return cursor;
            });
    when(raw.iterator())
        .thenAnswer(
            ignored -> {
              MongoCursor<Document> cursor = mock(MongoCursor.class);
              var iterator = input.iterator();
              when(cursor.hasNext()).thenAnswer(call -> iterator.hasNext());
              when(cursor.next()).thenAnswer(call -> iterator.next());
              return cursor;
            });
    List<Document> emitted = new ArrayList<>();
    AggregateIterable<Document> aggregate = mock(AggregateIterable.class, RETURNS_SELF);
    when(db.aggregate(anyList()))
        .thenAnswer(
            invocation -> {
              List<Document> pipeline = invocation.getArgument(0);
              emitted.addAll(
                  pipeline
                      .getFirst()
                      .get("$documents", Document.class)
                      .getList("$literal", Document.class));
              return aggregate;
            });
    new MongoLiveRollupStore(db, "events", Duration.ofSeconds(1), privacy)
        .recompute(1794600015000L, rules);
    assertThat(emitted).allMatch(d -> !d.toJson().contains("203.0.113.42"));
    return emitted;
  }
}
